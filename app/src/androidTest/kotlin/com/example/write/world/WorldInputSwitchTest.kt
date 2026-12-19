package com.example.write.world

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.write.WriteTheme
import com.example.write.daylightPalette
import com.example.write.nightPalette
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorldInputSwitchTest {
    @get:Rule val compose = createComposeRule()

    @Test fun bothDirectionsKeepTheirDraftAndSelectedTintInDayAndNight() {
        val copy = World("switch-test", "测试副本", places = listOf(WorldPresets.main, "工作室"), place = "工作室",
            roles = listOf(WorldRole("测试角色", "", "role")), casts = mapOf("工作室" to listOf("role")))
        val book = WorldBook(listOf(copy), copy.id)
        val repo = WorldRepository(object : WorldStore {
            override suspend fun read() = book
            override suspend fun select(id: String) = Unit
            override fun commit(before: World, after: World) = error("Draft switches must not commit a turn")
        }) { error("No model call on a field switch") }
        val resume = object : WorldResume {
            override fun read() = WorldAddress(copy.id, copy.place, copy.activeConversationId)
            override fun write(value: WorldAddress) = Unit
        }
        var dark by mutableStateOf(false)
        val drafts = WorldDrafts().also { it[copy] = WorldDraft(targetId = "role") }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val ui = remember { WorldController(scope, drafts, repo, resume) }
            LaunchedEffect(ui) { ui.load() }
            WriteTheme(dark = dark) { Box(Modifier.width(302.dp)) { WorldContent(ui, {}, {}) } }
        }
        compose.waitUntil(8000) { compose.onAllNodes(hasTestTag("world.draft") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        for (night in listOf(false, true)) {
            compose.runOnIdle { dark = night }
            val toggle = compose.onNodeWithTag("world.split").assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
            val palette = if (night) nightPalette else daylightPalette
            fun assertArrows(scene: Boolean) {
                val pixels = toggle.captureToImage().toPixelMap()
                val ink = if (scene) palette.primary else palette.onSurfaceVariant
                fun span(upper: Boolean): Int {
                    val ys = if (upper) pixels.height / 4 until pixels.height / 2
                             else pixels.height / 2 until pixels.height * 3 / 4
                    var left = pixels.width
                    var right = -1
                    for (y in ys) for (x in pixels.width / 4 until pixels.width * 3 / 4) {
                        val c = pixels[x, y]
                        if (maxOf(abs(c.red - ink.red), abs(c.green - ink.green), abs(c.blue - ink.blue)) < .08f) {
                            left = minOf(left, x)
                            right = maxOf(right, x)
                        }
                    }
                    return right - left + 1
                }
                val top = span(true)
                val bottom = span(false)
                val delta = if (scene) bottom - top else top - bottom
                assertTrue("both arrows must render; only the active row is longer (scene=$scene, night=$night, top=$top, bottom=$bottom)",
                    minOf(top, bottom) > 2 && delta >= with(compose.density) { 2.dp.toPx() })
            }
            assertArrows(scene = false)
            val speech = compose.onNodeWithTag("world.draft")
            val fieldRect = speech.fetchSemanticsNode().boundsInRoot
            val modeRect = toggle.fetchSemanticsNode().boundsInRoot
            val sendRect = compose.onNodeWithTag("world.send").fetchSemanticsNode().boundsInRoot
            val cancelTarget = compose.onNodeWithContentDescription("取消指定回应").fetchSemanticsNode().boundsInRoot
            assertTrue("the separate target control must not cover either text or switch",
                cancelTarget.left > fieldRect.left && cancelTarget.right <= modeRect.left + 1)
            assertTrue("both actions are inside the narrow field", modeRect.top >= fieldRect.top &&
                modeRect.bottom <= fieldRect.bottom && modeRect.left > fieldRect.left && sendRect.right <= fieldRect.right)
            assertTrue("switch precedes Send without overlap", modeRect.right <= sendRect.left + 1)
            compose.onNode(hasTestTag("world.split") and hasAnyAncestor(hasTestTag("world.composer-tools"))).assertDoesNotExist()
            // In a narrow targeted conversation the geometric center may be the *cancel-recipient*
            // button. Tap the editable region just inside its start padding, as a user entering text does.
            speech.performTouchInput { click(androidx.compose.ui.geometry.Offset(24.dp.toPx(), center.y)) }
            speech.performTextReplacement("保留对白")
            compose.onNodeWithContentDescription("取消指定回应").assertExists()
            val layouts = mutableListOf<TextLayoutResult>()
            speech.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            // TextLayoutResult may include scrollable layout beyond its viewport (e.g. OEM input methods).
            // Measure the rendered line's ink separately from the editor's available visual interval.
            val available = cancelTarget.left - fieldRect.left
            val inkWidth = layouts.filter { it.lineCount > 0 }.maxOfOrNull { it.getLineRight(0) - it.getLineLeft(0) } ?: 0f
            assertTrue("visible text fits before actions: ink=" + inkWidth + " px, available=" + available +
                " field=" + fieldRect + " cancel=" + cancelTarget + " mode=" + modeRect + " send=" + sendRect,
                inkWidth > 0 && inkWidth + with(compose.density) { 16.dp.toPx() } <= available + 1f)
            toggle.assertContentDescriptionEquals("切换到场景与动作").performTouchInput { click(center) }
            val scene = compose.onNodeWithTag("world.scene-draft")
            scene.assertIsFocused().performTextReplacement("保留场景")
            toggle.assertContentDescriptionEquals("切换到我说")
            assertArrows(scene = true)
            toggle.performClick()
            speech.assertTextContains("保留对白")
            toggle.performClick()
            scene.assertTextContains("保留场景")
            toggle.performClick()
        }
    }
}