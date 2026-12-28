package com.example.write.localai

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** No chat or KV session is ever shared between turns, books or writing modes. */
internal object LiteGenerator {
    @OptIn(ExperimentalApi::class)
    fun open(model: File): Engine {
        // Without decode counters a stopped-at-limit response can become a false memory.
        ExperimentalFlags.enableBenchmark = true
        return Engine(
            EngineConfig(
                modelPath = model.absolutePath,
                backend = Backend.CPU(threadCount = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)),
                cacheDir = ":nocache",
            ),
        ).apply { initialize() }
    }

    internal data class Request(
        val instruction: String,
        val history: List<Pair<String, String>>,
        val current: String,
        val maxTokens: Int?,
        val state: Boolean,
        val recovery: Boolean,
        val planSchema: String? = null,
    )

    // Keep reply first. The original engine still validates paths, ownership and evidence.
    internal fun stateSchema(recovery: Boolean): String {
        val replyField = if (recovery) "" else """"reply":{"type":"string"},"""
        val required = if (recovery) "" else """"reply","""
        return """{"type":"object","properties":{$replyField"stateChanges":{"type":"array","items":{"type":"object"}}},"required":[$required"stateChanges"],"additionalProperties":false}"""
    }

    internal sealed interface Event {
        data class Delta(val text: String) : Event
        data class Finished(val limited: Boolean) : Event
    }

    // This lease belongs to a single call protected by LocalModels' mutex.
    internal class Lease(val engine: Engine) {
        @Volatile var draining: Drain? = null
    }
    internal class Drain(val session: Conversation, val finished: CompletableDeferred<Unit>)

    @OptIn(ExperimentalApi::class)
    fun stream(lease: Lease, request: Request, constrain: Boolean): Flow<Event> = flow {
        val prompt = request.instruction.takeIf { it.isNotBlank() }
        val config = ConversationConfig(
            systemInstruction = prompt?.let { Contents.of(it) },
            initialMessages = request.history.map { (role, content) ->
                if (role == "assistant") Message.model(content) else Message.user(content)
            },
            maxOutputToken = request.maxTokens,
            automaticToolCalling = false,
            extraContext = mapOf("enable_thinking" to false),
            thinkingConfig = ThinkingConfig(enableThinking = false),
            samplerConfig = SamplerConfig(
                topK = 40,
                topP = 0.92,
                temperature = when {
                    request.recovery -> 0.15
                    request.state -> 0.48
                    else -> 0.75
                },
                seed = Random.nextInt(1, Int.MAX_VALUE),
            ),
            enableResponseFormat = constrain,
        )
        val format = if (constrain) ResponseFormat.json(
            request.planSchema ?: stateSchema(request.recovery)) else null
        val session = lease.engine.createConversation(config)
        try {
            // Native callbacks cannot suspend; the SDK's default Flow silently drops chunks
            // if its 64-slot buffer fills; engine context/cancellation bounds the generation.
            val chunks = Channel<String>(if (request.maxTokens == null) 1024 else Channel.UNLIMITED)
            val done = CompletableDeferred<Unit>()
            val callback = object : MessageCallback {
                override fun onMessage(message: Message) {
                    val delta = message.contents.toString()
                    if (delta.isNotEmpty() && chunks.trySend(delta).isFailure)
                        chunks.close(com.example.ourworld.core.data.ApiError(503, "设备来不及接收模型输出，本轮已停止。"))
                }
                override fun onDone() {
                    done.complete(Unit)
                    chunks.close()
                }
                override fun onError(throwable: Throwable) {
                    done.complete(Unit)
                    chunks.close(throwable)
                }
            }
            currentCoroutineContext().ensureActive()
            session.sendMessageAsync(request.current, callback, responseFormat = format)
            try {
                for (delta in chunks) emit(Event.Delta(delta))
                val decoded = runCatching { session.getBenchmarkInfo().lastDecodeTokenCount }.getOrNull()
                emit(Event.Finished(request.maxTokens != null && decoded != null && decoded >= request.maxTokens))
            } finally {
                chunks.cancel()
                if (!done.isCompleted) {
                    // Do not delete the JNI handle or reuse its engine until native decode ends.
                    withContext(NonCancellable) {
                        runCatching { session.cancelProcess() }
                        if (withTimeoutOrNull(2_500L) { done.await() } == null) {
                            // A broken driver must not keep the mutex locked. Transfer ownership
                            // instead of touching a native session that can still emit callbacks.
                            lease.draining = Drain(session, done)
                        }
                    }
                }
            }
        } finally {
            if (lease.draining == null) session.close()
        }
    }.flowOn(Dispatchers.IO)
}
