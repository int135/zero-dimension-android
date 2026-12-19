package com.example.write.localai

import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.core.data.LocalModelMessage
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Optional device smoke. Push a public test-only model to cache/probe.litertlm first.
 * Never replace an installed model, and never infer from a private manuscript. */
class RealModelSmokeTest {
    @Test
    fun streamWithLocalFixture() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val fixture = File(app.cacheDir, "probe.litertlm")
        assumeTrue("Provide cache/probe.litertlm to exercise real inference", fixture.isFile)
        assumeTrue("Use an empty installation for this test", LocalModels.info(app) == null)
        val model = LocalModelClient(app, localOnly = true)
        assertNull(model.hint())
        LocalModels.install(app, fixture.name, fixture.length(), {}) { fixture.inputStream() }
        try {
            assertNotNull(model.hint())
            assertEquals(fixture.length(), LocalModels.info(app)?.bytes)
            val invalid = runCatching {
                LocalModels.install(app, "invalid.litertlm", 16, {}) { ByteArray(16).inputStream() }
            }
            assertTrue(invalid.isFailure)
            assertEquals(fixture.name, model.hint()?.model)
            var reason = ""
            var chunks = 0
            val reply = StringBuilder()
            model.reply(
                listOf(LocalModelMessage("user", "只用中文写一句描写春天的话。")),
                maxOutputTokens = 36,
                onFinishReason = { reason = it },
            ).collect { reply.append(it); chunks++ }
            assertTrue(reply.isNotBlank())
            assertTrue(chunks > 0)
            assertTrue(reason == "stop" || reason == "length")
            android.util.Log.i("Write.ModelSmoke", "Real CPU inference: ${reply.length} chars, $chunks deltas, $reason")
        } finally {
            LocalModels.remove(app)
        }
        assertNull(model.hint())
    }
}
