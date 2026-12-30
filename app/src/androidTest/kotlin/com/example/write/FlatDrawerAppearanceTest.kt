package com.example.write

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.abs
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FlatDrawerAppearanceTest {
    @get:Rule val compose = createComposeRule()

    @Test @SdkSuppress(minSdkVersion = 26)
    fun dayAndNightHaveFlatSquareEdgesAndSingleSelection() {
        val night = mutableStateOf(false)
        compose.setContent {
            WriteTheme(dark = night.value) {
                WriteDrawer(true, false, false, false, false, {}, {}, {}, {}, {}, {},
                    darkTheme = night.value, onToggleTheme = { night.value = !night.value }) { open ->
                    Box(Modifier.fillMaxSize()) { OpenMenuButton(open) }
                }
            }
        }
        compose.onNodeWithContentDescription("打开菜单").performClick()
        val sheet = compose.onNodeWithTag("write-drawer")
        val book = compose.onNodeWithText("书架")
        fun delta(a: Color, b: Color) =
            maxOf(abs(a.red-b.red), abs(a.green-b.green), abs(a.blue-b.blue))
        for ((mode, scheme) in listOf("day" to daylightPalette, "night" to nightPalette)) {
            val drawerBackground = if (mode == "night") nightPageSurface else scheme.surface
            compose.onNodeWithText("零次元").assertIsDisplayed()
            compose.onNodeWithText("让灵感长成一个世界").assertIsDisplayed()
            compose.onNodeWithText("保持好奇，一起生长。").assertDoesNotExist()
            book.assertIsSelected()
            compose.onNodeWithText("游戏").assertIsNotEnabled()
            val rule = compose.onNodeWithTag("write-drawer-footer-rule")
            rule.assertIsDisplayed()
            val ruleBounds = rule.fetchSemanticsNode().boundsInRoot
            val toolBounds = compose.onNodeWithTag("write-drawer-tools").fetchSemanticsNode().boundsInRoot
            assertTrue("One fine divider sits above the existing tools", ruleBounds.height <= with(compose.density) { 1.dp.toPx() } + 1 && ruleBounds.bottom <= toolBounds.top + 1)
            val image = sheet.captureToImage()
            val pixels = image.toPixelMap()
            val w = pixels.width
            val h = pixels.height
            for (x in listOf(2, w - 3)) for (y in listOf(2, h/2, h - 3)) {
                assertTrue("The drawer must reach each outer corner in " + mode,
                    delta(pixels[x, y], drawerBackground) < .025f)
            }
            val row = book.fetchSemanticsNode().boundsInRoot
            val panel = sheet.fetchSemanticsNode().boundsInRoot
            // The first branch must still join the section's trunk and lead into the selected row.
            val branchStart = (row.left - panel.left) - with(compose.density) { 25.dp.toPx() }
            fun px(dp: Int) = with(compose.density) { dp.dp.toPx() }
            fun marked(x: Float, y: Float): Boolean =
                (-2..2).any { dx -> (-2..2).any { dy ->
                    delta(pixels[x.toInt()+dx, y.toInt()+dy], drawerBackground) > .09f
                } }
            assertTrue("Missing vertical tree trunk", marked(branchStart + px(3), row.top-panel.top+px(8)))
            assertTrue("Missing branch elbow", marked(branchStart + px(14), row.center.y-panel.top))
            val x = (row.right-panel.left).toInt()-3
            val y = (row.top-panel.top).toInt()+with(compose.density) { 5.dp.roundToPx() }
            assertTrue("Selected branch keeps the plain drawer background", delta(pixels[x,y], drawerBackground) < .025f)
            if (InstrumentationRegistry.getArguments().getString("drawerPreviews") == "true") {
                val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
                File(cache, "drawer-flat-" + mode + ".png").outputStream().use {
                    image.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            if (mode == "day") compose.onNodeWithContentDescription("切换到夜间主题").performClick()
        }
    }
    @Test
    fun compactWindowAndLargerTypeKeepBrandAndToolsOutsideScrollableGroups() {
        val density = compose.density.density
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density, 1.6f)) {
                MaterialTheme(colorScheme = nightPalette) {
                    Box(Modifier.size(width = 290.dp, height = 320.dp)) {
                        WriteDrawer(true, false, false, false, false, {}, {}, {}, {}, {}, {}) { open ->
                            Box(Modifier.fillMaxSize()) { OpenMenuButton(open) }
                        }
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("打开菜单").performClick()
        fun rect(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val before = listOf(rect("write-drawer-brand"), rect("write-drawer-footer-rule"), rect("write-drawer-tools"))
        val pane = rect("write-drawer")
        assertTrue(before.first().top >= pane.top && before.last().bottom <= pane.bottom)
        assertTrue(before[0].bottom < before[1].top && before[1].bottom <= before[2].top)
        compose.onNodeWithText("零次元").assertIsDisplayed()
        compose.onNodeWithText("让灵感长成一个世界").assertIsDisplayed()
        compose.onNodeWithText("保持好奇，一起生长。").assertDoesNotExist()
        compose.onNodeWithText("角色").performScrollTo().assertIsDisplayed()
        assertEquals(before, listOf(rect("write-drawer-brand"), rect("write-drawer-footer-rule"), rect("write-drawer-tools")))
        compose.onNodeWithContentDescription("设置").assertIsDisplayed()
    }

}
