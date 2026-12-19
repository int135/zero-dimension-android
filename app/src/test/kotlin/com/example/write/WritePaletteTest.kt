package com.example.write

import androidx.compose.ui.graphics.Color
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

    @Test fun selectionTintReferencesOldNightLavenderWithoutRecoloringText() {
        val night = nightPalette
        assertEquals(Color(0xFFCCBEF1), night.primary)
        assertEquals(Color(0xFF3A3154), night.primaryContainer)
        assertEquals(Color(0xFFF1EDF6), night.onSurface)
        assertEquals(Color(0xFF171420), night.background)
        assertEquals(Color(0xFF241F33), night.surface)
        assertEquals(.65f, SelectedSurfaceOpacity, .001f)
        for (colors in listOf(daylightPalette, nightPalette)) {
            for (background in listOf(colors.surface, colors.background)) {
                val tint = mix(colors.primaryContainer, background, SelectedSurfaceOpacity)
                assertTrue(contrast(colors.primary, tint) >= 4.5)
            }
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
