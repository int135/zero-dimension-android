package com.example.write.localai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.LocalModelClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AiSettingsTest {
    @Test fun isolatedSyntheticKeyRoundTripWithoutConnecting() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue("Use an isolated installation", !AiSettings.read(app).hasKey)
        assertFalse(LocalModelClient(app).online)
        val synthetic = "synthetic-fixture-only"
        val address = "https://offline-test.invalid/v1"
        try {
            AiSettings.enable(app, address, "fake", synthetic)
            val first = AiSettings.read(app)
            assertTrue(LocalModelClient(app).online)
            assertFalse(LocalModelClient(app, localOnly = true).online)
            assertEquals(synthetic, AiSettings.token(app, first))
            val fields = app.getSharedPreferences("write_api_v1", 0).all
            check(fields.values.none { it.toString().contains(synthetic) })
            AiSettings.offline(app)
            assertFalse(LocalModelClient(app).online)
            assertTrue(AiSettings.read(app).hasKey)
            assertTrue(runCatching { AiSettings.token(app, first) }.isFailure)
            assertTrue(runCatching { AiSettings.enable(app, "https://other.invalid", "fake", "") }.isFailure)
            AiSettings.enable(app, address, "fake", "")
            assertTrue(LocalModelClient(app).online)
        } finally {
            AiSettings.offline(app, forget = true)
        }
        assertFalse(AiSettings.read(app).hasKey)
    }
}
