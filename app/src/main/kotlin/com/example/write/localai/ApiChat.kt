package com.example.write.localai

import com.example.ourworld.core.data.ApiError
import com.example.ourworld.core.data.ApiIssue
import com.example.ourworld.core.data.LocalModelMessage
import com.example.ourworld.core.data.PublicReplyObservation
import java.io.BufferedReader
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal sealed interface ApiEvent {
    class Text(val value: String) : ApiEvent
    class Finished(val reason: String) : ApiEvent
}

/** Only the already packed conversation crosses this boundary. No archive, sync or model discovery. */
internal class ApiChat(
    private val connect: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
) {
    fun stream(
        profile: AiProfile,
        token: () -> String,
        messages: List<LocalModelMessage>,
        maxTokens: Int?,
        timeoutMillis: Int,
        jsonOutput: Boolean,
        streaming:Boolean=true,
        onPublicReply: ((PublicReplyObservation) -> Unit)? = null,
    ): Flow<ApiEvent> = flow {
        if (!profile.online(false)) throw ApiError(403, "尚未启用 API。")
        val url = URL(chatEndpoint(profile.address))
        val payload = JSONObject().put("model", profile.model).put("stream", streaming)
            .put("messages", JSONArray().apply {
                messages.forEach { message ->
                    put(JSONObject().put("role", message.role).put("content", message.text))
                }
            })
        maxTokens?.let { payload.put("max_tokens", it.coerceIn(1, 8192)) }
        if (jsonOutput) payload.put("response_format", JSONObject().put("type", "json_object"))
        if (url.host.equals("api.deepseek.com", ignoreCase = true)) {
            payload.put("thinking", JSONObject().put("type", "disabled"))
        }
        val bytes = payload.toString().toByteArray()
        val evidence = ResponseEvidence()
        val idleMillis = timeoutMillis.coerceIn(1_000, 180_000)
        try {
            val secret = token()
            currentCoroutineContext().ensureActive()
            val connection = connect(url)
            coroutineScope {
                // Disconnect promptly on cancellation even while the IO worker is blocked on a read.
                val cleanup = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { runCatching { connection.disconnect() } }
                }
                // Socket timeouts restart on every byte, including SSE heartbeats and
                // hidden reasoning. Only public text should extend the generation wait.
                // A failed child cancels this scope and triggers cleanup even in readLine().
                val lastProgress = AtomicLong(System.nanoTime())
                val deadline = launch(start = CoroutineStart.UNDISPATCHED) {
                    while (true) {
                        val elapsed = (System.nanoTime() - lastProgress.get()) / 1_000_000L
                        val remaining = idleMillis - elapsed
                        if (remaining <= 0) throw SocketTimeoutException()
                        delay(remaining)
                    }
                }
                try {
                    connection.apply {
                        requestMethod = "POST"
                        instanceFollowRedirects = false
                        useCaches = false
                        connectTimeout = 15_000
                        readTimeout = idleMillis
                        doOutput = true
                        setFixedLengthStreamingMode(bytes.size)
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        setRequestProperty("Accept", if(streaming) "text/event-stream, application/json" else "application/json")
                        // Do not let gzip buffer a short stream until the next compressed block.
                        if (streaming) setRequestProperty("Accept-Encoding", "identity")
                        setRequestProperty("Authorization", "Bearer $secret")
                    }
                    currentCoroutineContext().ensureActive()
                    connection.outputStream.use { it.write(bytes) }
                    evidence.written = true
                    val status = connection.responseCode
                    if (status !in 100..599) throw IOException()
                    evidence.http = status
                    onPublicReply?.invoke(PublicReplyObservation.Http(status))
                    if (status !in 200..299) throw serviceError(status, connection)
                    val input = connection.inputStream
                    val body = if (streaming && connection.contentEncoding.equals("gzip", ignoreCase = true))
                        GZIPInputStream(input) else input
                    LimitedResponse(body).bufferedReader(Charsets.UTF_8).use { reader ->
                        parse(reader, evidence, onPublicReply) { event ->
                            currentCoroutineContext().ensureActive()
                            if (event is ApiEvent.Text && event.value.isNotBlank()) lastProgress.set(System.nanoTime())
                            emit(event)
                        }
                    }
                } finally {
                    deadline.cancel()
                    cleanup.cancel()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            // Never relay a service error body, token, URL, or lower-level exception message.
            val problem = when (failure) {
                is ApiError -> failure
                is SocketTimeoutException -> evidence.interrupted(408,
                    if (evidence.http in 200..299) "API 长时间未返回新的有效内容，已停止等待。"
                    else "API 请求超时。")
                is SSLException -> evidence.interrupted(503, "API 的 HTTPS 连接发生错误。")
                is IOException -> evidence.interrupted(503, "API 连接中断。")
                is JSONException -> malformed()
                else -> ApiError(503, "API 调用未完成，请检查 AI 配置。")
            }
            // 配置、解密和 HTTP 拒绝沿用各自的错误，不能把应用错误码当作收到的 HTTP 状态。
            if (problem.issue == null && evidence.http !in 200..299) throw problem
            throw ApiError(problem.status, problem.message.orEmpty() + evidence.summary(), problem.issue)
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun parse(
        reader: BufferedReader, evidence: ResponseEvidence,
        onPublicReply: ((PublicReplyObservation) -> Unit)?,
        send: suspend (ApiEvent) -> Unit,
    ) {
        var reason: String? = null
        var hasText = false
        val leadingWhitespace = StringBuilder()
        val prefix=PrefixProof()
        var pendingSnapshot:String?=null
        var reasoningOnly=false
        var otherFormat=false
        var hasWhitespace=false
        suspend fun publish(text:String?) {
            if (text.isNullOrEmpty()) return
            if(!hasText && text.isBlank()) {
                hasWhitespace=true
                leadingWhitespace.append(text)
                return
            }
            val visible=if(!hasText && leadingWhitespace.isNotEmpty())
                leadingWhitespace.append(text).toString().also { leadingWhitespace.clear() } else text
            prefix.append(visible)
            hasText=true
            send(ApiEvent.Text(visible))
        }
        suspend fun publishSnapshot(value:String) {
            if(!hasText) {
                // Undisplayed whitespace is not evidence against the authoritative full snapshot.
                leadingWhitespace.clear()
                publish(value)
            } else {
                val offset=prefix.checkedOffset(value) ?: throw malformed()
                publish(value.substring(offset))
            }
        }
        fun publicPart(message:JSONObject?, source:String):String? {
            if(message==null) return null
            if(message.opt("role")?.let { it!=JSONObject.NULL && it!="assistant" }==true) { otherFormat=true;return null }
            if ((message.opt("refusal") as? String)?.isNotEmpty()==true) throw ApiError(422,"服务未接受本次请求，请调整内容后重试。")
            if(listOf("reasoning_content","reasoning","thinking").any {
                val field=message.opt(it)
                (field is String && field.isNotBlank()) || (field is JSONArray && field.length()>0)
            }) reasoningOnly=true
            val content=message.opt("content")
            return when(content) {
                is String -> content
                is JSONArray -> buildString {
                    for(i in 0 until content.length()) {
                        val part=content.optJSONObject(i)
                        when(part?.opt("type")) {
                            "text","output_text" -> (part.opt("text") as? String)?.let(::append) ?: run {otherFormat=true}
                            "reasoning","thinking","reasoning_text","summary_text" -> reasoningOnly=true
                            "refusal" -> throw ApiError(422,"服务未接受本次请求，请调整内容后重试。")
                            else -> otherFormat=true
                        }
                    }
                }
                null,JSONObject.NULL -> null
                else -> { otherFormat=true;null }
            }.also { if (message.has("content")) evidence.publicPart(source,content,it) }
        }
        while (true) {
            currentCoroutineContext().ensureActive()
            val line = reader.readLine()?.trim() ?: break
            if (line.isEmpty() || line.startsWith(':') || line.startsWith("event:")) continue
            val streaming = line.startsWith("data:")
            val data = if (streaming) line.removePrefix("data:").trim()
                else if (line.startsWith('{')) line + reader.readText() else throw malformed()
            if (data == "[DONE]") break
            val frame = JSONObject(data)
            if (frame.has("error")) throw malformed()
            val choices = frame.optJSONArray("choices") ?: throw malformed()
            if (choices.length() == 0) continue // optional stream usage
            // n is never requested: keep choice zero, even if an intermediary reorders alternatives.
            val choice=(0 until choices.length()).mapNotNull { choices.optJSONObject(it) }
                .firstOrNull { it.optInt("index",-1)==0 } ?: choices.optJSONObject(0)?.takeUnless { it.has("index") } ?: continue
            // Observe only the selected public text. Empty/whitespace-only replies and
            // errors can otherwise be rejected before emitting the normal text event.
            val observedReason = choice.opt("finish_reason") as? String
            observedReason?.let { onPublicReply?.invoke(PublicReplyObservation.Finish(it)) }
            val delta=choice.optJSONObject("delta")
            val part=publicPart(delta,"delta")
            val snapshot=publicPart(choice.optJSONObject("message"),"message")
            // A rejected/filtered terminal frame does not become public text in the
            // existing reply path. Keep its reason and any earlier available prefix.
            if (observedReason == null || observedReason in setOf("stop", "length")) {
                part?.let { onPublicReply?.invoke(PublicReplyObservation.Delta(it)) }
                snapshot?.let { onPublicReply?.invoke(PublicReplyObservation.Snapshot(it)) }
            }
            if(choice.has("text") && !choice.isNull("text")) otherFormat=true
            reason=choice.opt("finish_reason") as? String ?: reason
            evidence.reason = reason
            val terminal=reason!=null || !streaming
            if(terminal && reason !in setOf("stop","length")) break
            if(!part.isNullOrEmpty()) {
                pendingSnapshot?.let {publishSnapshot(it)}
                pendingSnapshot=null
                publish(part)
            }
            if(!snapshot.isNullOrBlank()) pendingSnapshot=snapshot
            else if(!snapshot.isNullOrEmpty() && !hasText) hasWhitespace=true
            if(terminal) pendingSnapshot?.let { publishSnapshot(it) }
            if (!streaming || reason != null) break
        }
        if (reason == "content_filter") throw ApiError(422, "服务未接受本次内容。")
        if (reason == "tool_calls" || reason == "function_call")
            throw ApiError(502, "API 返回了工具调用而非聊天正文；请使用支持直接文本回复的模型。")
        if (reason == null) throw evidence.interrupted(502, "API 回复不完整，未收到结束原因。")
        if (reason != "stop" && reason != "length") throw malformed()
        if(!hasText && reason=="stop" && !otherFormat && !reasoningOnly && hasWhitespace)
            throw ApiError(502,"API 已结束，但正文只有空白字符。",ApiIssue.WHITESPACE_ONLY)
        if (!hasText) throw ApiError(502,when {
            reason=="length" -> "模型在返回正文前已达到服务的长度上限。"
            otherFormat -> "API 已结束，但未返回兼容的聊天正文格式。请确认服务支持 Chat Completions 的文本回复。"
            reasoningOnly -> "API 返回了推理字段，但没有返回可显示的正文。请检查该模型是否支持直接输出聊天正文。"
            else -> "API 已正常结束，但返回的聊天正文为空。"
        }, if (otherFormat) ApiIssue.INVALID_PUBLIC_CONTENT else null)
        send(ApiEvent.Finished(reason))
    }

    private fun malformed() = ApiError(502, "API 返回格式不兼容或回复不完整，请检查模型和服务地址。", ApiIssue.INVALID_PUBLIC_CONTENT)

    private fun serviceError(status: Int, connection: HttpsURLConnection): ApiError {
        // Look only for recognized machine-readable context errors. Never display provider bodies.
        if (status == 400 || status == 422) {
            val codes = runCatching { connection.errorStream?.use { input ->
                val data = ByteArray(8192)
                var used = 0
                while (used < data.size) {
                    val count = input.read(data, used, data.size - used)
                    if (count <= 0) break
                    used += count
                }
                val error = JSONObject(String(data, 0, used, Charsets.UTF_8)).optJSONObject("error")
                listOf(error?.optString("code"), error?.optString("type"))
            } }.getOrNull().orEmpty()
            if (codes.any { it in setOf("context_length_exceeded", "context_window_exceeded") })
                return ApiError(413, "服务报告本轮超过模型上下文；请分段发送或换用更长上下文的模型。")
        }
        return ApiError(status, when (status) {
        401, 403 -> "API 认证失败，请检查密钥及模型权限。"
        402 -> "API 余额不足，请检查服务账户。"
        429 -> "API 请求过于频繁，请稍后再试。"
        404 -> "API 地址或模型不存在，请检查高级设置。"
        413 -> "API 拒绝了过大的请求；请分段发送。"
        400, 422 -> "API 不接受此次请求，请检查模型与请求格式。"
        in 300..399 -> "已拒绝 API 跳转，请直接填写最终 HTTPS 地址。"
        else -> "API 暂不可用（$status），请稍后再试。"
        })
    }
}

// 只在本次调用内统计可公开的 content，失败时显示。字段名和结束原因均来自白名单。
private class ResponseEvidence {
    var written = false
    var http = 0
    var reason: String? = null
    private val fields = linkedSetOf<String>()
    private var length = 0
    private var visible = 0

    fun publicPart(source: String, content: Any?, text: String?) {
        val type = when (content) {
            is String -> "string"
            is JSONArray -> "array"
            null, JSONObject.NULL -> "null"
            else -> "other"
        }
        fields += "$source.$type"
        if (text != null) {
            length += text.length
            visible += text.count { !it.isWhitespace() }
        }
    }

    fun interrupted(status: Int, message: String) = ApiError(status, message,
        if (http == 0) ApiIssue.NO_HTTP_RESPONSE else ApiIssue.RESPONSE_INTERRUPTED)

    fun summary(): String {
        if (http == 0) return if (written) "（请求已写出，未取得 HTTP 响应）" else "（连接或写入阶段，未取得 HTTP 响应）"
        val end = when (reason) {
            null -> "无结束标记"
            "stop", "length", "tool_calls", "function_call", "content_filter" -> reason
            else -> "其他结束标记"
        }
        val types = fields.joinToString("/").ifEmpty { "无 content" }
        return "（HTTP $http，$end，$types，公开字段共 ${length} 字符，非空白 ${visible}）"
    }
}

/** Validate cumulative terminal snapshots without retaining another full copy of a long stream.
 * Hash UTF-16 code units explicitly so the result doesn't depend on a chunk splitting a surrogate pair. */
private class PrefixProof {
    private val sha=java.security.MessageDigest.getInstance("SHA-256")
    private val scratch=ByteArray(512)
    private var count=0
    private fun feed(target:java.security.MessageDigest,s:String,n:Int) {
        var offset=0
        while(offset<n) {
            val size=minOf(scratch.size/2,n-offset)
            for(i in 0 until size) {
                val ch=s[offset+i].code
                scratch[2*i]=(ch ushr 8).toByte();scratch[2*i+1]=ch.toByte()
            }
            target.update(scratch,0,size*2)
            offset+=size
        }
    }
    fun append(value:String) { feed(sha,value,value.length);count+=value.length }
    // Called only on hybrid/cumulative streams. Rebuild the digest from validated public bytes for the next snapshot.
    fun checkedOffset(complete:String):Int? {
        if(complete.length<count) return null
        val candidate=java.security.MessageDigest.getInstance("SHA-256")
        feed(candidate,complete,count)
        if(!java.security.MessageDigest.isEqual(candidate.digest(),sha.digest())) return null
        feed(sha,complete,count)
        return count
    }
}

private class LimitedResponse(source: InputStream) : FilterInputStream(source) {
    private var remaining = 4 * 1024 * 1024
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (remaining == 0) throw ApiError(502, "API 回复过大，已停止接收。")
        val count = super.read(buffer, offset, minOf(remaining, length))
        if (count > 0) remaining -= count
        return count
    }
}
