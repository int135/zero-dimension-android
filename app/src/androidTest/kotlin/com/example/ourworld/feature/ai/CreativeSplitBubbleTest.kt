package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import com.example.write.ToolbarProbe
import com.example.write.WriteBodySize
import com.example.write.WriteTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CreativeSplitBubbleTest {
    @get:Rule val compose = createComposeRule()

    @Test fun bothThemesKeepSmallHeadersAndActualInputsAndOnlyMainlineOptIn() {
        val night = mutableStateOf(false)
        val size = mutableStateOf(WriteBodySize.SMALL)
        val scene = "看看这块牌子：\n\n【我说】\n原样保留。"
        val speech = "早安🐉。"
        val saved = AiMessage("user", CreativeInput(true, scene, speech).message(), id = 1, splitInput = true)
        val literal = "【我说】\n普通消息"
        compose.setContent {
            WriteTheme(dark = night.value, bodySize = size.value) {
                Column {
                    ChatMessage(saved, interactive = true, showCreativeSplit = true)
                    ChatMessage(AiMessage("user", literal, id = 2, splitInput = false),
                        interactive = true, showCreativeSplit = true)
                    ChatMessage(AiMessage("user", "【我说】\n群聊消息", id = 3, splitInput = true), interactive = true)
                }
            }
        }
        fun font(node: SemanticsNodeInteraction): Float {
            val results = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            return results.first().layoutInput.style.fontSize.value
        }
        for (dark in listOf(false, true)) for (bodySize in listOf(WriteBodySize.SMALL, WriteBodySize.LARGE)) {
            compose.runOnIdle { night.value = dark; size.value = bodySize }
            for ((key, label, body) in listOf(Triple("scene", "场景与动作", scene), Triple("speech", "我", speech))) {
                val title = compose.onNodeWithTag("creative.bubble.$key.title")
                val text = compose.onNodeWithText(body)
                title.assertIsDisplayed().assertTextEquals(label)
                text.assertIsDisplayed().assertTextEquals(body)
                assertTrue("heading must be smaller than body", font(title) < font(text))
            }
            compose.onNodeWithText(literal).assertIsDisplayed()
            compose.onNodeWithText("【我说】\n群聊消息").assertIsDisplayed()
        }
    }

    @Test fun bothFieldsKeepTurnCommandsAndCanSelectTheirActualInput() {
        val toolbar = ToolbarProbe()
        var rolledBack = false
        var cutoff = false
        val source = CreativeInput(true, "场景发生了变化。", "我说了这些话🐉。")
        compose.setContent {
            WriteTheme {
                CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides toolbar) {
                    ChatMessage(AiMessage("user", source.message(), splitInput = true), interactive = true,
                        showCreativeSplit = true, rollbackEnabled = true, onRollback = { rolledBack = true },
                        onNovel = { cutoff = true })
                }
            }
        }
        for ((key, text) in listOf("scene" to source.scene, "speech" to source.dialogue)) {
            val node = compose.onNodeWithText(text)
            node.performTouchInput { longClick(Offset(8.dp.toPx(), 10.dp.toPx())) }
            compose.waitUntil(3000) { toolbar.provider != null }
            val choice = compose.runOnIdle {
                assertTrue(toolbar.entries().any { it.label == "复制整条原文" })
                assertTrue(toolbar.entries().any { it.label == "回滚此轮" })
                assertTrue(toolbar.entries().any { it.label == "到这里成章" })
                toolbar.command(if (key == "scene") "回滚此轮" else "到这里成章")
            }
            node.performTextInputSelection(TextRange(0, text.length))
            node.assertTextEquals(text)
            compose.runOnIdle(choice)
        }
        assertTrue(rolledBack)
        assertTrue(cutoff)
    }
}
