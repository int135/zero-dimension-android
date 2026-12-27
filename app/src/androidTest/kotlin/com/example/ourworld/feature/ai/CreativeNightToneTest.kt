package com.example.ourworld.feature.ai

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.example.write.WritePageSurface
import com.example.write.WriteTheme
import com.example.write.daylightPalette
import com.example.write.nightPalette
import java.io.File
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CreativeNightToneTest {
    @get:Rule val compose = createComposeRule()

    @Test fun realProseSplitBubbleAndInputUseThemeInkInBothThemes() {
        val dark = mutableStateOf(false)
        val editable = mutableStateOf(true)
        val prose = "风吹过窗边，我听到了铃声。"
        val speech = "我回来了，夜色真美。"
        val draft = "继续创作：看见了远方的灯。"
        compose.setContent {
            WriteTheme(dark = dark.value) {
                WritePageSurface(creative = true) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ChatMessage(AiMessage("assistant", prose), interactive = true, showCreativeSplit = true)
                        ChatMessage(AiMessage("user", CreativeInput(true, "天色渐暗。", speech).message(),
                            splitInput = true), interactive = true, showCreativeSplit = true)
                        CreativeComposer(CreativeInput(true, dialogue = draft), false, editable.value, true,
                            false, {}, {}, {}, {})
                    }
                }
            }
        }
        fun assertInk(node: SemanticsNodeInteraction, expected: Color) {
            val pixels = node.assertIsDisplayed().captureToImage().toPixelMap()
            var found = 0
            for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
                val actual = pixels[x, y]
                if (maxOf(abs(actual.red-expected.red), abs(actual.green-expected.green),
                        abs(actual.blue-expected.blue)) < .04f) found++
            }
            assertTrue("Expected theme ink $expected in actual drawing; found $found pixels", found > 4)
        }
        for (isNight in listOf(false, true)) {
            compose.runOnIdle { dark.value = isNight }
            compose.waitForIdle()
            val colors = if (isNight) nightPalette else daylightPalette
            assertInk(compose.onNodeWithText(prose), colors.onSurface)
            assertInk(compose.onNodeWithText(speech), colors.onPrimaryContainer)
            assertInk(compose.onNodeWithTag("creative.bubble.speech.title"), colors.onSurfaceVariant)
            assertInk(compose.onNodeWithTag("creative.input"), colors.onSurface)
            val screenshot = compose.onNodeWithTag("write.window-surface").captureToImage().asAndroidBitmap()
            val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
                if (isNight) "creative-night-tone.png" else "creative-day-tone.png")
            file.outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val input = compose.onNodeWithTag("creative.input")
        input.performClick()
        input.assertIsFocused()
        assertInk(input, nightPalette.onSurface)
        compose.runOnIdle { editable.value = false }
        input.assertIsNotEnabled()
        assertInk(input, nightPalette.onSurfaceVariant)
    }
}
