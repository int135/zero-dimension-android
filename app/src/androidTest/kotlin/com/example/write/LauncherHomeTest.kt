package com.example.write

import android.content.Intent
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LauncherHomeTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun launcherStartsInCenterStudioAndRestoresTheLibraryOnResumeAndRecreate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val launch = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
        assertEquals(Intent.ACTION_MAIN, launch.action)
        assertTrue(launch.hasCategory(Intent.CATEGORY_LAUNCHER))
        ActivityScenario.launch<MainActivity>(launch).use { scenario ->
            fun studio() {
                compose.waitUntil(8000) {
                    compose.onAllNodes(hasTestTag("creative.input") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("creative.tab.STUDIO").assertIsSelected()
                compose.onNodeWithContentDescription("创作").assertIsSelected()
            }
            studio() // No tap: this was a MAIN/LAUNCHER start.
            compose.onNodeWithContentDescription("作品").performClick()
            compose.onNodeWithTag("library.tab.new").assertIsSelected()
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.onNodeWithTag("library.tab.new").assertIsSelected()
            scenario.recreate()
            compose.onNodeWithTag("library.tab.new").assertIsSelected()
            pressBack()
            studio()
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            val deadline = SystemClock.uptimeMillis() + 5000L
            while (scenario.state != Lifecycle.State.DESTROYED && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(40)
            }
            assertEquals("Back at the home editor must not open the library or trap the user",
                Lifecycle.State.DESTROYED, scenario.state)
        }
    }
}
