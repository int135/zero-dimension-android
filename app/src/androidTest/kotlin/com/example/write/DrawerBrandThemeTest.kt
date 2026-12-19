package com.example.write

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

class DrawerBrandThemeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun oneBrandUsesTheActivePaletteAndTheRenderedCjkSubtitleIsOblique() {
        val phrase = "让灵感长成一个世界"
        val third = daylightPalette.copy(primaryContainer = Color(0xFFEEE1C6),
            primary = Color(0xFFE9DAB8), onPrimaryContainer = Color(0xFF4B331D))
        var scheme by mutableStateOf(daylightPalette)
        var reference by mutableIntStateOf(0)
        compose.setContent {
            MaterialTheme(colorScheme = scheme) {
                if (reference == 0) {
                    WriteDrawer(true, false, false, false, false, {}, {}, {}, {}, {}, {}) { open ->
                        Box(Modifier.fillMaxSize()) { OpenMenuButton(open) }
                    }
                } else {
                    Box(Modifier.fillMaxSize().background(scheme.surface)) {
                        Text(phrase, Modifier.testTag("reference"),
                            style = MaterialTheme.typography.labelSmall.copy(fontStyle = FontStyle.Normal,
                                textGeometricTransform = TextGeometricTransform(skewX = if (reference == 2) -.18f else 0f)),
                            color = scheme.onSurfaceVariant)
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("打开菜单").performClick()
        var actual: ImageBitmap? = null
        for ((colors, ink) in listOf(daylightPalette to daylightPalette.primary, nightPalette to nightPalette.primary,
            third to third.onPrimaryContainer)) {
            compose.runOnIdle { scheme = colors }
            compose.onNodeWithText("零次元").assertIsDisplayed()
            val subtitle = compose.onNodeWithText(phrase).assertIsDisplayed()
            if (colors == daylightPalette) actual = subtitle.captureToImage()
            val pixels = compose.onNodeWithTag("write-drawer-brand-logo")
                .assertWidthIsEqualTo(39.dp).assertHeightIsEqualTo(39.dp).captureToImage().toPixelMap()
            fun near(x: Color,y: Color) = maxOf(abs(x.red-y.red),abs(x.green-y.green),abs(x.blue-y.blue)) < .025f
            var paperCount = 0; var inkCount = 0
            for(y in 0 until pixels.height) for(x in 0 until pixels.width) {
                if(near(pixels[x,y],colors.primaryContainer)) paperCount++
                if(near(pixels[x,y],ink)) inkCount++
            }
            assertTrue("Paper must come from the currently supplied color scheme",paperCount > pixels.width*pixels.height/3)
            assertTrue("The logo must have a readable themed nib and zero",inkCount > pixels.width*pixels.height/35)
        }
        compose.runOnIdle { scheme = daylightPalette; reference = 1 }
        val upright = compose.onNodeWithTag("reference").captureToImage()
        compose.runOnIdle { reference = 2 }
        val slanted = compose.onNodeWithTag("reference").captureToImage()
        fun inkMaskDifference(a:ImageBitmap,b:ImageBitmap):Int {
            val ap=a.toPixelMap();val bp=b.toPixelMap()
            val threshold=(daylightPalette.surface.luminance()+daylightPalette.onSurfaceVariant.luminance())/2f
            var best=Int.MAX_VALUE
            for(dx in -1..1) for(dy in -1..1) {
                var mismatches=0
                for(y in 2 until minOf(a.height,b.height)-2) for(x in 2 until minOf(a.width,b.width)-2) {
                    if((ap[x,y].luminance()<threshold)!=(bp[x+dx,y+dy].luminance()<threshold)) mismatches++
                }
                best=minOf(best,mismatches)
            }
            return best
        }
        val original = requireNotNull(actual)
        val uprightMismatch = inkMaskDifference(original,upright);val italicMismatch = inkMaskDifference(original,slanted)
        assertTrue("Compare actual Chinese ink pixels: upright=$uprightMismatch vs single oblique=$italicMismatch",
            uprightMismatch > italicMismatch + 20)
    }
}