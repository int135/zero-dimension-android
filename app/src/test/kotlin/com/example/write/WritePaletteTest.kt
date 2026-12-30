package com.example.write

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WritePaletteTest {
    @Test fun dayCopiesTheOriginalAndroidPalette() {
        val day = daylightPalette
        assertEquals(Color(0xFF41644D), day.primary)
        assertEquals(Color.White, day.onPrimary)
        assertEquals(Color(0xFFE5EEE1), day.primaryContainer)
        assertEquals(Color(0xFFF3F6F0), day.background)
        assertEquals(Color(0xFFFCFEFA), day.surface)
        assertEquals(Color(0xFF23372B), day.onBackground)
        assertEquals(day.onBackground, day.onSurface)
        assertEquals(day.onBackground, day.onPrimaryContainer)
        assertEquals(Color(0xFF58685A), day.onSurfaceVariant)
        assertEquals(Color(0xFFDCE5D9), day.outlineVariant)
        assertEquals(day.background, day.surfaceContainer)
        assertTrue(contrast(day.outline, day.surface) >= 3.0)
    }

    @Test fun nightLavenderSelectionAndDaySelectionAreLegible() {
        val night = nightPalette
        assertEquals(Color(0xFFCEA9FF), night.primary)
        assertEquals(Color(0xFF39294F), night.primaryContainer)
        assertEquals(Color(0xFFDDCFFF), night.onSurface)
        assertEquals(Color(0xFF0B0712), night.background)
        assertEquals(Color(0xFF120D1B), nightPageSurface)
        assertEquals(Color(0xFF21192F), night.surface)
        assertEquals(.65f, SelectedSurfaceOpacity, .001f)
        for (colors in listOf(daylightPalette, nightPalette)) {
            for (background in listOf(colors.surface, colors.background)) {
                val tint = mix(colors.primaryContainer, background, SelectedSurfaceOpacity)
                assertTrue(contrast(colors.primary, tint) >= 4.5)
            }
        }
    }

    @Test fun nightTextInputBubbleMenuAndSelectionAllRetainContrast() {
        val palette = nightPalette
        val backgrounds = listOf(palette.background, nightPageSurface, palette.surface, palette.surfaceContainerLow,
            palette.surfaceContainer, palette.surfaceContainerHigh, palette.surfaceContainerHighest, palette.surfaceBright)
        for (background in backgrounds) {
            assertTrue(contrast(palette.onSurface, background) >= 4.5)
            assertTrue(contrast(palette.onSurfaceVariant, background) >= 4.5)
            assertTrue(contrast(palette.primary, background) >= 4.5)
            assertTrue(contrast(palette.outline, background) >= 3.0)
        }
        for (ink in listOf(palette.onSurface, palette.onPrimaryContainer, palette.onSurfaceVariant)) {
            assertTrue(ink != Color.White && ink.blue > ink.red && ink.red > ink.green)
        }
        assertTrue(contrast(palette.onPrimaryContainer, palette.primaryContainer) >= 4.5)
        assertTrue(contrast(palette.onSurfaceVariant, palette.primaryContainer) >= 4.5)
        assertTrue(contrast(palette.onPrimary, palette.primary) >= 4.5)
        // ContactScreen uses this actual interpolation for the night player bubble.
        val contactMine = lerp(palette.primaryContainer, palette.primary, .23f)
        assertTrue(contrast(palette.onPrimaryContainer, contactMine) >= 4.5)
        for (ink in listOf(palette.onSurface, palette.onPrimaryContainer)) {
            assertTrue(contrast(ink, nightSelectionColors.backgroundColor) >= 4.5)
        }
    }

    private fun mix(front: Color, back: Color, fraction: Float): Color {
        fun at(a: Float, b: Float) = a * fraction + b * (1f - fraction)
        return Color(at(front.red, back.red), at(front.green, back.green), at(front.blue, back.blue))
    }

    private fun contrast(a: Color, b: Color): Double {
        fun linear(c: Float) = if (c <= .04045f) c.toDouble() / 12.92 else ((c + .055) / 1.055).pow(2.4)
        fun light(color: Color) = .2126 * linear(color.red) + .7152 * linear(color.green) + .0722 * linear(color.blue)
        val left = light(a); val right = light(b)
        return (maxOf(left, right) + .05) / (minOf(left, right) + .05)
    }
}
