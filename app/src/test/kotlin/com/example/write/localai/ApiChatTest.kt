package com.example.write.localai

import com.example.ourworld.core.data.ApiError
import com.example.ourworld.core.data.ApiIssue
import com.example.ourworld.core.data.LocalModelMessage
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URL
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** All exchanges terminate in memory. No DNS lookup, credential, or manuscript is required. */
class ApiChatTest {
    private val config = AiProfile(enabled = true, hasKey = true)
    private val messages = listOf(
        LocalModelMessage("system", "返回 JSON 格式的正文和状态。"),
        LocalModelMessage("user", "测试开头"),
        LocalModelMessage("assistant", "第一轮"),
        LocalModelMessage("user", "续写。"),
    )

    private open class Fake(
        val body: String, val code: Int = 200, val blocked: CountDownLatch? = null,
    ) : HttpsURLConnection(URL("https://test.invalid")) {
        val sent = ByteArrayOutputStream()
        @Volatile var closed = false
        private val released = CountDownLatch(1)
        override fun getOutputStream() = sent
        override fun getResponseCode() = code
        override fun getInputStream(): InputStream = if (blocked == null) body.byteInputStream() else object : InputStream() {
            override fun read(): Int {
                blocked.countDown()
                released.await(6, TimeUnit.SECONDS)
                return -1
            }
        }
        override fun connect() = Unit
        override fun disconnect() { closed = true; released.countDown() }
        override fun usingProxy() = false
        override fun getCipherSuite() = "fake"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates() = emptyArray<Certificate>()
    }

    private fun stream(fake: Fake, profile: AiProfile = config, json: Boolean = true) =
        ApiChat { fake }.stream(profile, { "synthetic-token" }, messages, 1024, 9000, json)

    @Test fun offlineAndLocalOnlyCannotDispatch() = runBlocking {
        assertFalse(AiProfile().online(false))
        assertFalse(config.online(true))
        assertTrue(config.online(false))
        var calls = 0
        var unlocks = 0
        for (profile in listOf(AiProfile(), config.copy(enabled = false), config.copy(hasKey = false))) {
            val error = runCatching {
                ApiChat { calls++; Fake("") }.stream(profile, { unlocks++; "" }, messages, 60, 2000, false).toList()
            }.exceptionOrNull()
            assertEquals(403, (error as ApiError).status)
        }
        assertEquals(0, calls)
        assertEquals(0, unlocks)
    }

    @Test fun requiresHttpsAndBindsSavedKeyToExactEndpoint() {
        val endpoint = "https://api.deepseek.com/chat/completions"
        assertEquals(endpoint, chatEndpoint(DEEPSEEK))
        assertTrue(config.sameService("$endpoint/"))
        assertFalse(config.sameService("https://api.deepseek.com.other.invalid"))
        assertFalse(config.sameService("$DEEPSEEK/v1"))
        assertEquals("https://example.org/v1/chat/completions", chatEndpoint("https://example.org/v1/"))
        for (invalid in listOf("http://example.org", "https://name@example.org", "https://x.org?t=1",
            "https://x.org#id", "https://x.org/../v1", "https://x.org:99999", "file:///test", "https://x.org/%2e")) {
            assertTrue(invalid, runCatching { chatEndpoint(invalid) }.exceptionOrNull() is ApiError)
        }
    }

    @Test fun streamKeepsStructuredContentAndOmitsReasoningAndToken() = runBlocking {
        val fake = Fake("""
            : keep-alive
            data: {"choices":[{"delta":{"reasoning_content":"不应写入正文"},"finish_reason":null}]}

            data: {"choices":[{"delta":{"content":"{\"reply\":\"海风\","},"finish_reason":null}]}
            data: {"choices":[{"delta":{"content":"\"stateChanges\":[]}"},"finish_reason":"stop"}]}
            data: [DONE]
        """.trimIndent())
        val events = stream(fake).toList()
        val text = events.filterIsInstance<ApiEvent.Text>().joinToString("") { it.value }
        assertEquals("海风", JSONObject(text).getString("reply"))
        assertEquals(0, JSONObject(text).getJSONArray("stateChanges").length())
        assertFalse(text.contains("不应写入正文"))
        assertEquals("stop", (events.last() as ApiEvent.Finished).reason)
        assertTrue(fake.closed)
        assertFalse(fake.instanceFollowRedirects)
        assertEquals("Bearer synthetic-token", fake.getRequestProperty("Authorization"))
        assertFalse(fake.sent.toString("UTF-8").contains("synthetic-token"))
        val payload = JSONObject(fake.sent.toString("UTF-8"))
        assertEquals("deepseek-flash", payload.getString("model"))
        assertEquals("disabled", payload.getJSONObject("thinking").getString("type"))
        assertEquals("json_object", payload.getJSONObject("response_format").getString("type"))
        val turns = payload.getJSONArray("messages")
        assertEquals(messages.size, turns.length())
        messages.forEachIndexed { i, msg ->
            assertEquals(msg.role, turns.getJSONObject(i).getString("role"))
            assertEquals(msg.text, turns.getJSONObject(i).getString("content"))
        }
    }

    @Test fun compatibleNonStreamingProviderAndLengthStop() = runBlocking {
        val fake = Fake("""{"choices":[{"message":{"content":"临时稿"},"finish_reason":"length"}]}""")
        val events = stream(fake, config.copy(address = "https://example.org/v1", model = "custom"), false).toList()
        assertEquals("临时稿", (events.first() as ApiEvent.Text).value)
        assertEquals("length", (events.last() as ApiEvent.Finished).reason)
        val payload = JSONObject(fake.sent.toString("UTF-8"))
        assertEquals("custom", payload.getString("model"))
        assertFalse(payload.has("response_format"))
        assertFalse(payload.has("thinking"))
    }

    @Test fun rejectsRedirectAuthenticationFailureAndTruncatedStreamWithoutLeakingResponse() = runBlocking {
        for (status in listOf(307, 401, 429, 503, 200)) {
            val fake = Fake("""data: {"choices":[{"delta":{"content":"private-body"}}]}""", status)
            val error = runCatching { stream(fake).toList() }.exceptionOrNull() as ApiError
            assertEquals(if (status == 200) 502 else status, error.status)
            assertFalse(error.message.orEmpty().contains("private-body"))
            assertTrue(fake.closed)
        }
    }

    @Test fun ordinaryApiOmitsArtificialLimitKeepsLongCurrentInputAndOnlyFinalTextParts() = runBlocking {
        val live = "这段长文本。".repeat(5000) + "真正末尾"
        val reply = "一次完整回复。".repeat(5300) + "正文末尾"
        val chunks = org.json.JSONArray().put(JSONObject().put("type","reasoning").put("text","隐藏字段"))
            .put(JSONObject().put("type","text").put("text",reply))
        val choice = JSONObject().put("message", JSONObject().put("content", chunks)).put("finish_reason","stop")
        val fake = Fake(JSONObject().put("choices", org.json.JSONArray().put(choice)).toString())
        for (local in listOf(false, true)) {
            assertNull(com.example.ourworld.core.data.replyTokenCap(true,false,null,local))
            assertNotNull(com.example.ourworld.core.data.replyTokenCap(false,true,null,local))
            assertEquals(640,com.example.ourworld.core.data.replyTokenCap(false,false,640,local))
        }
        val events = ApiChat { fake }.stream(config, { "synthetic" }, listOf(LocalModelMessage("user",live)),
            null, 9000, false).toList()
        assertEquals(reply,events.filterIsInstance<ApiEvent.Text>().joinToString("") { it.value })
        val payload = JSONObject(fake.sent.toString("UTF-8"))
        assertFalse(payload.has("max_tokens"))
        assertEquals(live,payload.getJSONArray("messages").getJSONObject(0).getString("content"))
    }

    @Test fun emptyStopActualLengthAndRefusalAreDistinctAndDoNotLeakHiddenText() = runBlocking {
        fun body(reason: String) = """{"choices":[{"message":{"reasoning_content":"私密内部字段","content":null},"finish_reason":"$reason"}]}"""
        for ((reason,word) in listOf("stop" to "没有返回可显示的正文","length" to "长度上限","tool_calls" to "工具调用","content_filter" to "未接受")) {
            val issue = runCatching { stream(Fake(body(reason))).toList() }.exceptionOrNull() as ApiError
            assertTrue(issue.message.orEmpty().contains(word))
            assertFalse(issue.message.orEmpty().contains("私密内部字段"))
        }
    }

    @Test fun whitespaceOnlyDoesNotStartATurnAndRealLeadingWhitespaceIsPreserved() = runBlocking {
        fun frame(content: String, reason: String? = null) = "data: " + JSONObject().put("choices",
            org.json.JSONArray().put(JSONObject().put("delta",JSONObject().put("content",content))
                .put("finish_reason",reason ?: JSONObject.NULL))).toString() + "\n\n"
        val blanks = mutableListOf<ApiEvent>()
        val failed = runCatching { stream(Fake(frame("  \n") + frame("\t", "stop"))).collect { blanks += it } }
        assertTrue(failed.exceptionOrNull() is ApiError)
        assertTrue(blanks.isEmpty())
        val actual = stream(Fake(frame("\n  ") + frame("海风","stop"))).toList()
        assertEquals("\n  海风", actual.filterIsInstance<ApiEvent.Text>().joinToString("") { it.value })
    }

    @Test fun terminalEmptyDeltaCannotHideOrRepeatPublicCompletionSnapshot() = runBlocking {
        fun answer(vararg frames:String):String {
            val fake=Fake(frames.joinToString("\n\n"){ "data: "+it }+"\n\ndata: [DONE]\n")
            return runBlocking { stream(fake).toList().filterIsInstance<ApiEvent.Text>().joinToString(""){it.value} }
        }
        val terminal="""{"choices":[{"index":0,"delta":{},"message":{"role":"assistant","content":"海风吹来了。","reasoning_content":"不显示"},"finish_reason":"stop"}]}"""
        assertEquals("海风吹来了。",answer(terminal))
        assertEquals("海风吹来了。",answer("""{"choices":[{"index":0,"delta":{"content":"海风"}}]}""",terminal))
        assertEquals("海风吹来了。",answer("""{"choices":[{"delta":{"content":"海风吹来了。"}}]}""",terminal))
        val raw=Fake(terminal)
        assertEquals("海风吹来了。",stream(raw).toList().filterIsInstance<ApiEvent.Text>().single().value)
    }

    @Test fun stagedPublicSnapshotsAndAlternateChoicesNeverDuplicateOrShowHiddenValues() = runBlocking {
        suspend fun answer(vararg frames:String):String = stream(Fake(frames.joinToString("\n\n"){ "data: "+it }))
            .toList().filterIsInstance<ApiEvent.Text>().joinToString(""){it.value}
        val first="""{"choices":[{"index":0,"delta":{},"message":{"role":"assistant","content":"海"}}]}"""
        val mid="""{"choices":[{"index":0,"message":{"role":"assistant","content":"海风"}}]}"""
        val end="""{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}"""
        assertEquals("海风",answer(first,mid,end))
        assertEquals("海风来了",answer(first,mid,"""{"choices":[{"index":0,"delta":{"content":"来了"},"finish_reason":"stop"}]}"""))
        assertEquals("甲",answer("""{"choices":[{"index":1,"delta":{"content":"另一个答案"},"finish_reason":"stop"},{"index":0,"delta":{"content":"甲"},"finish_reason":"stop"}]}"""))
        val error=runCatching { answer("""{"choices":[{"delta":{"content":"矛盾的开头"}}]}""",first,end) }.exceptionOrNull() as ApiError
        assertTrue(error.message.orEmpty().contains("不兼容"))
        for((msg,expect) in listOf("""{"role":"assistant","content":null}""" to "正文为空",
            """{"role":"assistant","content":"   "}""" to "空白",
            """{"role":"assistant","content":null,"reasoning_content":"不显示内部值"}""" to "推理字段",
            """{"role":"assistant","content":[{"type":"不显示类型","text":"不显示未知值"}]}""" to "兼容",
            """{"role":"tool","content":"不显示工具数据"}""" to "兼容")) {
            val issue=runCatching {answer("""{"choices":[{"message":$msg,"finish_reason":"stop"}]}""")}.exceptionOrNull() as ApiError
            assertTrue(issue.message,expect in issue.message.orEmpty());assertFalse("不显示" in issue.message.orEmpty())
        }
    }

    @Test fun distinguishNoHeadersFromInterruptedBodyAndEarlyEof() = runBlocking {
        suspend fun fail(fake: Fake): ApiError {
            var calls = 0
            val failure = runCatching {
                ApiChat { calls++; fake }.stream(config, { "synthetic" }, messages, null, 9000, false).toList()
            }.exceptionOrNull() as ApiError
            assertEquals(1, calls)
            assertTrue(fake.closed)
            assertFalse(failure.message.orEmpty().contains("private"))
            return failure
        }
        val before = fail(object : Fake("") {
            override fun getOutputStream(): ByteArrayOutputStream = throw java.io.IOException("private")
        })
        assertEquals(ApiIssue.NO_HTTP_RESPONSE, before.issue)
        assertTrue("写入阶段" in before.message.orEmpty())
        val timeout = fail(object : Fake("") {
            override fun getResponseCode(): Int = throw java.net.SocketTimeoutException("private")
        })
        assertEquals(408, timeout.status)
        assertEquals(ApiIssue.NO_HTTP_RESPONSE,timeout.issue)
        assertTrue("请求已写出" in timeout.message.orEmpty())
        assertEquals(ApiIssue.NO_HTTP_RESPONSE,fail(Fake("",-1)).issue)
        val after = fail(object : Fake("") {
            override fun getInputStream(): InputStream = throw java.io.IOException("private")
        })
        assertEquals(ApiIssue.RESPONSE_INTERRUPTED,after.issue)
        assertTrue("HTTP 200" in after.message.orEmpty())
        val partial = fail(Fake("""data: {"choices":[{"delta":{"content":"private"}}]}"""))
        assertEquals(ApiIssue.RESPONSE_INTERRUPTED,partial.issue)
        assertTrue("非空白 7" in partial.message.orEmpty())
        val conflict = fail(Fake("""data: {"choices":[{"delta":{"content":"a"},"message":{"content":"private"},"finish_reason":"stop"}]}"""))
        assertEquals(ApiIssue.INVALID_PUBLIC_CONTENT, conflict.issue)
        assertTrue("非空白 8" in conflict.message.orEmpty())
        val unknown = fail(Fake("""{"choices":[{"message":{"content":"private"},"finish_reason":"private"}]}"""))
        assertTrue("其他结束标记" in unknown.message.orEmpty())
    }

    @Test fun stopWithOnlySpacesIsDistinctFromUnreadableOrBlankEnvelope() = runBlocking {
        for (streaming in listOf(true,false)) {
            val packet = """{"choices":[{"delta":{},"message":{"content":"   "},"finish_reason":"stop"}]}"""
            val fake = Fake(if (streaming) "data: $packet\n\ndata: [DONE]\n" else packet)
            val events = mutableListOf<ApiEvent>()
            val failure = runCatching {
                ApiChat { fake }.stream(config, { "synthetic" }, messages, null, 9000, false, streaming)
                    .collect { events += it }
            }.exceptionOrNull() as ApiError
            assertTrue(events.isEmpty())
            assertEquals(ApiIssue.WHITESPACE_ONLY,failure.issue)
            assertTrue("HTTP 200，stop，message.string" in failure.message.orEmpty())
            assertTrue("共 3 字符，非空白 0" in failure.message.orEmpty())
            assertEquals(streaming,JSONObject(fake.sent.toString("UTF-8")).getBoolean("stream"))
        }
    }

    @Test fun stoppingGenerationClosesAStalledRead() = runBlocking {
        val started = CountDownLatch(1)
        val fake = Fake("", blocked = started)
        val job = launch(Dispatchers.Default) { stream(fake).toList() }
        assertTrue(withContext(Dispatchers.IO) { started.await(3, TimeUnit.SECONDS) })
        withTimeout(3000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled)
        assertTrue(fake.closed)
    }
}
