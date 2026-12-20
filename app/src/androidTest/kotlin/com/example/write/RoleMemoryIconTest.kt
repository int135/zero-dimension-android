package com.example.write

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class RoleMemoryIconTest {
    @get:Rule val compose = createComposeRule()

    // 用正式的按钮检查两种主题，确保开启时图形本身发生了变化。
    @Test fun brainWithCheckOrCrossInBothThemes() {
        compose.setContent {
            Column(Modifier.testTag("icons")) {
                for (dark in listOf(false, true)) WriteTheme(dark = dark) {
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 16.dp)) {
                            for (on in listOf(false, true)) {
                                Column(Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    RoleMemoryTool(on, true, "$dark-$on", "测试", {}) {}
                                    Text(if (on) "已开启" else "已关闭", style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
        for (dark in listOf(false, true)) {
            val palette = if (dark) nightPalette else daylightPalette
            fun ink(on: Boolean): Set<Int> {
                val node = compose.onNodeWithTag("$dark-$on").assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
                if (on) node.assertIsSelected() else node.assertIsNotSelected()
                val pixels = node.captureToImage().asAndroidBitmap()
                val tint = (if (on) palette.primary else palette.onSurface).toArgb()
                return buildSet {
                    for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
                        if (pixels.getPixel(x, y) == tint) add(y * pixels.width + x)
                    }
                }
            }
            val cross = ink(false)
            val check = ink(true)
            // 大脑轮廓重合，勾和叉各自有独立笔画，避免只靠换色表示开关。
            assertTrue(cross.intersect(check).size > cross.size / 2)
            assertTrue((cross - check).size > cross.size / 16)
            assertTrue((check - cross).size > check.size / 16)
        }
        if (InstrumentationRegistry.getArguments().getString("iconPreview") == "true") {
            val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "role-icons.png")
            val image = compose.onNodeWithTag("icons").captureToImage().asAndroidBitmap()
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
