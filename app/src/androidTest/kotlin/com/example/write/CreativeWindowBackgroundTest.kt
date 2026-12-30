package com.example.write

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Samples the actual editor, navigation row and inset on one Activity window; not a HomeTabs fixture. */
@RunWith(AndroidJUnit4::class)
class CreativeWindowBackgroundTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun noSeamAtNavigationInTheRealDayAndNightEditors() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = app.getSharedPreferences("write_appearance", Context.MODE_PRIVATE)
        val original = prefs.getString("theme", null)
        try {
            for ((mode, palette) in listOf("day" to daylightPalette, "night" to nightPalette)) {
                prefs.edit().putString("theme", mode).commit()
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.onNodeWithContentDescription("创作").performClick()
                    compose.waitUntil(8000L) {
                        compose.onAllNodes(hasTestTag("creative.input")).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("creative.tab.STUDIO").assertIsSelected()
                    val window = compose.onNodeWithTag("write.window-surface")
                    val rect = window.fetchSemanticsNode().boundsInRoot
                    val nav = compose.onNodeWithTag("home.tabs").fetchSemanticsNode().boundsInRoot
                    val image = window.captureToImage().toPixelMap()
                    val seam = (nav.top - rect.top).toInt()
                    val bottom = (nav.bottom - rect.top).toInt()
                    val x = 3 // clear of all icons, text, editor controls and system navigation glyphs
                    fun at(y: Int) = image[x, y.coerceIn(0, image.height - 1)]
                    fun close(a: Color, b: Color, tolerance: Float) =
                        maxOf(abs(a.red-b.red), abs(a.green-b.green), abs(a.blue-b.blue)) <= tolerance / 255f
                    assertTrue("Do not jump from body color back to surface at start of bottom bar ($mode)",
                        close(at(seam - 3), at(seam + 3), 3f))
                    assertTrue("Bottom row must sit on the end of the editor gradient ($mode)",
                        close(at(bottom - 3), palette.background, 4f))
                    // Outside the safe-content padding, the window still paints the same gradient.
                    if (bottom + 4 < image.height)
                        assertTrue("App-owned system navigation inset must not revert to surface ($mode)",
                            close(at(bottom + 3), at(bottom - 3), 3f))
                    assertTrue("Preserve the original top color rather than flattening the whole UI ($mode)",
                        close(at(5), if (mode == "night") nightPageSurface else palette.surface, 4f))
                }
            }
        } finally {
            val edit = prefs.edit()
            if (original == null) edit.remove("theme") else edit.putString("theme", original)
            edit.commit()
        }
    }
}

