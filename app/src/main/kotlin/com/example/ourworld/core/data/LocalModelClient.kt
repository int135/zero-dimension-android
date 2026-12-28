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

/** Optional in-memory observation of only the public model reply, not its request or reasoning. */
sealed interface PublicReplyObservation {
    data class Delta(val text: String) : PublicReplyObservation
    data class Snapshot(val text: String) : PublicReplyObservation
    data class Finish(val reason: String) : PublicReplyObservation
    data class Http(val status: Int) : PublicReplyObservation
}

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
        statePlanSchema: String? = null,
        onPublicReply: ((PublicReplyObservation) -> Unit)? = null,
        onRefusal: () -> Unit = {},
        onFinishReason: (String) -> Unit = {},
    ): Flow<String> = flow {
        val live = messages.lastOrNull()?.takeIf { it.role == "user" && it.text.isNotBlank() }
            ?: throw ApiError(400, "请先输入创作内容。")
        val statePlanOutput = statePlanSchema != null
        val structured = jsonOutput || statePlanOutput
        if (remote != null) {
            api.stream(remote, { unlock(app,remote) }, messages,
                replyTokenCap(freeform, structured, maxOutputTokens, local = false),
                readTimeoutMillis, structured,streaming=streamApi,onPublicReply=onPublicReply)
                .catch { failure ->
                    if (failure is ApiError && failure.status == 422) onRefusal()
                    // Generic Chat Completions endpoints have no configured capability flag.
                    // Do not auto-retry a paid structured request without its response_format.
                    if(statePlanOutput && failure is ApiError && failure.status in listOf(400,422) &&
                        failure.message.orEmpty().startsWith("API 不接受此次请求")) {
                        throw ApiError(failure.status,
                            "服务拒绝了角色状态生成请求，请确认模型支持 JSON 对象输出模式（response_format=json_object）。本轮未发送正文。",
                            failure.issue)
                    }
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
            maxTokens = replyTokenCap(freeform, structured, maxOutputTokens, local = true),
            state = jsonOutput && !statePlanOutput,
            recovery = jsonOutput && !statePlanOutput && "只输出含 stateChanges" in system,
            planSchema = statePlanSchema,
        )
        LocalModels.using(app) { engine ->
            var constrain = structured
            var hasText = false
            var failedConstraint = false
            var limited = false
            do {
                failedConstraint = false
                val leading = StringBuilder()
                LiteGenerator.stream(engine, request, constrain)
                    .catch { error ->
                        if (error is CancellationException || error !is Exception || !constrain || hasText) throw error
                        if (statePlanOutput) throw ApiError(422,
                            "本机角色状态生成的 JSON 约束请求未完成，请确认模型支持该格式。本轮未发送正文。")
                        // Some CPU/model combinations cannot initialize constrained decoding.
                        // Retain the complete state prompt; the old parser still validates JSON.
                        failedConstraint = true
                    }
                    .collect { event ->
                        when (event) {
                            is LiteGenerator.Event.Delta -> {
                                onPublicReply?.invoke(PublicReplyObservation.Delta(event.text))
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
                if (statePlanOutput || !constrain || hasText || limited) break
                if (!failedConstraint) onEmptyJsonRetry?.invoke()
                constrain = false
            } while (true)
            onPublicReply?.invoke(PublicReplyObservation.Finish(if (limited) "length" else "stop"))
            onFinishReason(if (limited) "length" else "stop")
            if (!hasText) throw ApiError(502, if(statePlanOutput)
                "本机模型没有返回完整的角色状态生成 JSON，本轮未发送正文。"
                else "模型没有生成正文，请缩短输入或更换兼容的指令模型。")
        }
    }.catch { error ->
        if (error is CancellationException || error is ApiError) throw error
        if (online) throw ApiError(503, "API 调用未完成，请检查 AI 配置。")
        throw ApiError(503, LocalModels.errorText(error))
    }
}
