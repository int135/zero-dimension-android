package com.example.write.translation

import android.net.Uri
import com.example.write.ToolbarProbe
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.ourworld.feature.ai.AiMessage
import com.example.ourworld.feature.ai.ChatMessage
import com.example.write.WriteTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranslationScreenTest {
    @get:Rule val compose = createComposeRule()

    private class ModelSource(choose: Boolean) : TranslationUiSource {
        val model = TranslationModel("d", "样本模型.litertlm", 4096, false)
        @Volatile var selected: String? = model.id.takeIf { choose }
        @Volatile var calls = 0
        @Volatile var received: String? = null
        override suspend fun options() = TranslationModels(listOf(model), selected, true)
        override suspend fun select(id: String) { selected = id }
        override suspend fun importModel(uri: Uri, progress: (String) -> Unit) = error("unexpected import")
        override suspend fun translate(text: String, direction: TranslationDirection, progress: (TranslationProgress) -> Unit): String {
            calls++
            received = text
            return "你好，码头。"
        }
    }

    @Test fun chatLongPressChangeRangeThenTranslateJustTheExcerpt() {
        val source = ModelSource(true)
        val toolbar = ToolbarProbe()
        val body = "开头。Hello, dock. 然后离开。"
        val selected = "Hello, dock."
        compose.setContent {
            WriteTheme {
                CompositionLocalProvider(LocalTranslationSource provides source, LocalTextContextMenuToolbarProvider provides toolbar) {
                    com.example.write.WriteDrawer(false, true, false, false, false, {}, {}, {}, {}, {}, {}) {
                        Column {
                            ChatMessage(AiMessage("user", "别选到这条"), interactive = true)
                            ChatMessage(AiMessage("assistant", body), interactive = true)
                        }
                    }
                }
            }
        }
        val node = compose.onNodeWithText(body)
        node.performTouchInput { longClick() }
        compose.waitUntil(3000) { toolbar.provider != null }
        compose.onNodeWithTag("write-drawer-tools").assertIsNotDisplayed()
        val translate = compose.runOnIdle {
            assertFalse(toolbar.entries().any { it.label in listOf("选择文本", "选择文字") })
            toolbar.command("翻译片段")
        }
        val start = body.indexOf(selected)
        node.performTextInputSelection(TextRange(start, start + selected.length))
        compose.runOnIdle(translate)
        compose.onNodeWithTag("translation.original").assertTextEquals(selected)
        assertEquals(0, source.calls)
        compose.onNodeWithTag("translation.run").performClick()
        compose.onNodeWithTag("translation.output").assertTextEquals("你好，码头。")
        assertEquals(selected, source.received)
        compose.onNodeWithText("关闭").performClick()
        node.assertIsDisplayed()
    }

    @Test fun applyOnlySelectedMultilinePassageNoWholeTurnAction() {
        val toolbar = ToolbarProbe()
        val body = "之前\n引文🐉\n下一行\n之后"
        val excerpt = "引文🐉\n下一行"
        var applied: String? = null
        var cutoff = false
        compose.setContent { WriteTheme {
            CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides toolbar) {
                ChatMessage(AiMessage("assistant", body), interactive = true,
                    onDraft = { applied = it }, onNovel = { cutoff = true })
            }
        } }
        val node = compose.onNodeWithText(body)
        // 宽屏长按整行中央可能落到文字右侧，直接按住首字。
        node.performTouchInput { longClick(Offset(8.dp.toPx(), 10.dp.toPx())) }
        compose.waitUntil(3000) { toolbar.provider != null }
        val applyExcerpt = compose.runOnIdle { toolbar.command("片段送至章节草稿") }
        val start = body.indexOf(excerpt)
        node.performTextInputSelection(TextRange(start, start + excerpt.length))
        compose.runOnIdle(applyExcerpt)
        assertEquals(excerpt, applied)
        assertFalse(cutoff)
    }

    @Test fun paragraphOffersExcerptTranslationWithoutInvokingIt() {
        val source = ModelSource(false)
        val toolbar = ToolbarProbe()
        compose.setContent { WriteTheme {
            CompositionLocalProvider(LocalTranslationSource provides source, LocalTextContextMenuToolbarProvider provides toolbar) {
                TranslationParagraph("Hello, dock.")
            }
        } }
        val node = compose.onNodeWithText("Hello, dock.")
        node.performTouchInput { longClick() }
        compose.waitUntil(3000) { toolbar.provider != null }
        val translate = compose.runOnIdle { toolbar.command("翻译片段") }
        node.performTextInputSelection(TextRange(0, 5))
        compose.runOnIdle(translate)
        compose.onNodeWithTag("translation.original").assertTextEquals("Hello")
        compose.onNodeWithTag("translation.run").assertIsNotEnabled()
        compose.onNodeWithText("请在设置 → 本机翻译模型中选择模型。").assertIsDisplayed()
        assertEquals(0, source.calls)
    }

    @Test fun modelSettingsSelectsWithoutRunningTranslation() {
        val source = ModelSource(false)
        compose.setContent {
            WriteTheme { CompositionLocalProvider(LocalTranslationSource provides source) { TranslationModelSettings({}) } }
        }
        compose.onNodeWithText("样本模型.litertlm").performClick()
        assertEquals(source.model.id, source.selected)
        assertEquals(0, source.calls)
    }
}
