package com.example.ourworld.core.data

import android.content.Context
import com.example.write.localai.AiProfile
import com.example.write.localai.AiSettings
import com.example.write.localai.ApiChat
import com.example.write.localai.ApiEvent
import com.example.write.localai.LiteGenerator
import com.example.write.localai.LocalModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow

data class LocalModelHint(val model: String)
data class LocalModelMessage(val role: String, val text: String)

// Unset on ordinary turns: let the chosen provider / native engine apply its own output limit.
internal fun replyTokenCap(freeform: Boolean, jsonOutput: Boolean, requested: Int?, local: Boolean): Int? = when {
    requested != null -> requested.coerceIn(1, if (local) 4096 else 8192)
    freeform && !jsonOutput -> null
    local -> if (jsonOutput) 2048 else 1280
    else -> if (jsonOutput) 4096 else 3072
}

/** A turn (including summaries and state repair) uses one pinned route. No automatic fallback. */
class LocalModelClient internal constructor(context: Context, private val remote:AiProfile?,private val api:ApiChat,
    private val unlock:(Context,AiProfile)->String) {
    constructor(context: Context,localOnly:Boolean=false):this(context,
        if(localOnly) null else AiSettings.read(context.applicationContext).takeIf{it.online(false)}, ApiChat(),AiSettings::token)
    private val app = context.applicationContext
    val online get() = remote != null

    suspend fun hint(): LocalModelHint? = when {
        remote != null -> LocalModelHint(remote.model)
        !LocalModels.supported -> null
        else -> LocalModels.info(app)?.let { LocalModelHint(it.name) }
    }

    fun reply(
        messages: List<LocalModelMessage>,
        maxOutputTokens: Int? = null,
        readTimeoutMillis: Int = 100_000,
        jsonOutput: Boolean = false,
        freeform: Boolean = false,
        onEmptyJsonRetry: (suspend () -> Unit)? = null,
        streamApi:Boolean=true,
        onRefusal: () -> Unit = {},
        onFinishReason: (String) -> Unit = {},
    ): Flow<String> = flow {
        val live = messages.lastOrNull()?.takeIf { it.role == "user" && it.text.isNotBlank() }
            ?: throw ApiError(400, "请先输入创作内容。")
        if (remote != null) {
            api.stream(remote, { unlock(app,remote) }, messages,
                replyTokenCap(freeform, jsonOutput, maxOutputTokens, local = false),
                readTimeoutMillis, jsonOutput,streaming=streamApi)
                .catch { failure ->
                    if (failure is ApiError && failure.status == 422) onRefusal()
                    throw failure
                }
                .collect { event ->
                    when (event) {
                        is ApiEvent.Text -> emit(event.value)
                        is ApiEvent.Finished -> onFinishReason(event.reason)
                    }
                }
            return@flow
        }
        val system = messages.filter { it.role == "system" }.joinToString("\n") { it.text }
        val request = LiteGenerator.Request(
            instruction = system,
            history = messages.dropLast(1).filter { it.role == "user" || it.role == "assistant" }
                .map { it.role to it.text },
            current = live.text,
            maxTokens = replyTokenCap(freeform, jsonOutput, maxOutputTokens, local = true),
            state = jsonOutput,
            recovery = jsonOutput && "只输出含 stateChanges" in system,
        )
        LocalModels.using(app) { engine ->
            var constrain = jsonOutput
            var hasText = false
            var failedConstraint = false
            var limited = false
            do {
                failedConstraint = false
                val leading = StringBuilder()
                LiteGenerator.stream(engine, request, constrain)
                    .catch { error ->
                        if (error is CancellationException || error !is Exception || !constrain || hasText) throw error
                        // Some CPU/model combinations cannot initialize constrained decoding.
                        // Retain the complete state prompt; the old parser still validates JSON.
                        failedConstraint = true
                    }
                    .collect { event ->
                        when (event) {
                            is LiteGenerator.Event.Delta -> {
                                if (!hasText && event.text.isBlank()) {
                                    if (leading.length.toLong() + event.text.length > CHAT_ROW_BYTES) throw chatStorageIssue()
                                    leading.append(event.text)
                                } else {
                                    val text = if (!hasText && leading.isNotEmpty()) {
                                        leading.append(event.text).toString().also { leading.clear() }
                                    } else event.text
                                    hasText = true
                                    emit(text)
                                }
                            }
                            is LiteGenerator.Event.Finished -> limited = event.limited
                        }
                    }
                if (!constrain || hasText || limited) break
                if (!failedConstraint) onEmptyJsonRetry?.invoke()
                constrain = false
            } while (true)
            onFinishReason(if (limited) "length" else "stop")
            if (!hasText) throw ApiError(502, "模型没有生成正文，请缩短输入或更换兼容的指令模型。")
        }
    }.catch { error ->
        if (error is CancellationException || error is ApiError) throw error
        if (online) throw ApiError(503, "API 调用未完成，请检查 AI 配置。")
        throw ApiError(503, LocalModels.errorText(error))
    }
}
