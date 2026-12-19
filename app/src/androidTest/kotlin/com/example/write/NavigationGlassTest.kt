package com.example.write

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.filters.SdkSuppress
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class NavigationGlassTest {
    @get:Rule val compose = createComposeRule()

    private fun difference(a: Color, b: Color) =
        maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    // A conspicuous parent color distinguishes a transparent row from a matching theme surface.
    @Test @SdkSuppress(minSdkVersion = 26)
    fun transparentBandAndInkActuallyTravelBetweenTabs() {
        val backdrop = Color(0xFFEDD8C5)
        val selected = mutableStateOf(HomeTab.WORKS)
        compose.setContent {
            MaterialTheme(colorScheme = daylightPalette) {
                Box(Modifier.fillMaxWidth().background(backdrop)) {
                    HomeTabs(selected.value) { selected.value = it }
                }
            }
        }
        val row = compose.onNodeWithTag("home.tabs")
        val origin = compose.onNodeWithContentDescription("作品")
        val destination = compose.onNodeWithContentDescription("创作")
        val rect = row.fetchSemanticsNode().boundsInRoot
        val a = (origin.fetchSemanticsNode().boundsInRoot.center.x - rect.left).toInt()
        val b = (destination.fetchSemanticsNode().boundsInRoot.center.x - rect.left).toInt()
        val idle = row.captureToImage().toPixelMap()
        val left = minOf(a, b)
        val right = maxOf(a, b)
        val distance = right - left
        val gap = (left + distance * 2 / 5)..(right - distance * 2 / 5)
        // Between glyphs and below the icons, the only moving pixels can be the shared marker.
        val bottom = (idle.height * 3 / 4) until idle.height
        fun hasInk(frame: androidx.compose.ui.graphics.PixelMap, columns: IntRange) =
            columns.any { x -> bottom.any { y -> difference(frame[x, y], backdrop) > .025f } }
        assertTrue(difference(idle[1, 1], backdrop) < .012f)
        assertTrue(hasInk(idle, a..a) && !hasInk(idle, b..b) && !hasInk(idle, gap))
        val clock = compose.mainClock
        clock.autoAdvance = false
        try {
            destination.performClick()
            var crossed = false
            repeat(16) {
                clock.advanceTimeBy(32)
                crossed = crossed || hasInk(row.captureToImage().toPixelMap(), gap)
            }
            clock.advanceTimeBy(1_200)
            val end = row.captureToImage().toPixelMap()
            assertTrue("Ink never entered the space between tabs", crossed)
            assertTrue(!hasInk(end, a..a) && hasInk(end, b..b) && !hasInk(end, gap))
            assertTrue(difference(end[1, 1], backdrop) < .012f)
            destination.assertIsSelected()
        } finally {
            clock.autoAdvance = true
        }
    }

    @Test @SdkSuppress(minSdkVersion = 26)
    fun changingAccentRecolorsSelectedGlyphWithoutMovingTabs() {
        val palette = mutableStateOf(daylightPalette)
        compose.setContent {
            MaterialTheme(colorScheme = palette.value) {
                Box(Modifier.fillMaxWidth().background(Color.White)) { HomeTabs(HomeTab.CREATE) {} }
            }
        }
        val tabs = HomeTab.entries.map { compose.onNodeWithContentDescription(it.label) }
        fun bounds() = tabs.map { it.fetchSemanticsNode().boundsInRoot }
        fun glyphContains(accent: Color): Boolean {
            val pixels = tabs[1].captureToImage().toPixelMap()
            // Centre third excludes the selection ink and focuses on the icon strokes.
            return (pixels.width / 4 until pixels.width * 3 / 4).any { x ->
                (pixels.height / 3 until pixels.height * 2 / 3).any { y ->
                    difference(pixels[x, y], accent) < .06f
                }
            }
        }
        val original = bounds()
        assertTrue(glyphContains(daylightPalette.primary))
        val accent = Color(0xFF923452)
        compose.runOnIdle { palette.value = daylightPalette.copy(primary = accent) }
        assertTrue(glyphContains(accent))
        assertEquals(original, bounds())
    }

    @Test @SdkSuppress(minSdkVersion = 26)
    fun rapidRetargetEndsAtLatestChoiceWithoutLeavingOldInk() {
        val backdrop = Color(0xFFF2DAAD)
        val selected = mutableStateOf(HomeTab.WORKS)
        compose.setContent {
            MaterialTheme(colorScheme = daylightPalette) {
                Box(Modifier.fillMaxWidth().background(backdrop)) {
                    HomeTabs(selected.value) { selected.value = it }
                }
            }
        }
        val row = compose.onNodeWithTag("home.tabs")
        val tabs = HomeTab.entries.map { compose.onNodeWithContentDescription(it.label) }
        val clock = compose.mainClock
        clock.autoAdvance = false
        try {
            tabs[2].performClick()
            clock.advanceTimeBy(96)
            tabs[1].performClick()
            clock.advanceTimeBy(1_500)
            tabs[1].assertIsSelected()
            val pixels = row.captureToImage().toPixelMap()
            val offset = row.fetchSemanticsNode().boundsInRoot.left
            for ((i, tab) in tabs.withIndex()) {
                val x = (tab.fetchSemanticsNode().boundsInRoot.center.x - offset).toInt()
                val ink = (pixels.height * 3 / 4 until pixels.height).any { y ->
                    difference(pixels[x, y], backdrop) > .025f
                }
                assertEquals("Settled ink on tab index " + i, i == 1, ink)
            }
        } finally {
            clock.autoAdvance = true
        }
    }
}
