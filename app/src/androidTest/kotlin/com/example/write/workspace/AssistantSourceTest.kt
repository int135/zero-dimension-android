package com.example.write.workspace

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Previewing material must work without a model and must never adopt a draft. */
@RunWith(AndroidJUnit4::class)
class AssistantSourceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun previewKeepsEarlyClueAndLatestLineWithoutEditingTheBook() {
        val clue = "阿霁把船票藏在左袖。"
        val last = "天亮时轮船驶近渡口。"
        val text = "冷雨落在桥上。".repeat(240) + clue + "灰潮淹没石阶。".repeat(680) + last
        val book = Book(1, "雾岛", "测试作者", "", 0, 1, text.length, 0)
        val chapter = Chapter(1, book.id, 1, "候船", text, 0, 0, text.length, "", false, 1, null)
        compose.setContent {
            MaterialTheme {
                AssistantDialog(
                    book, chapter, null, TextRange(text.length),
                    onClose = {},
                    onApply = { error("Preview must not overwrite the manuscript") },
                    onKeep = { error("Preview must not enqueue a draft") },
                )
            }
        }
        fun shows(part: String) = compose.onAllNodes(
            hasText(part, substring = true), useUnmergedTree = true,
        ).fetchSemanticsNodes().isNotEmpty()
        val toggle = compose.onNodeWithTag("workspace.source")
        toggle.performScrollTo().performClick()
        compose.waitUntil(10_000L) { shows(clue) && shows(last) }
        toggle.performScrollTo().performClick()
        compose.waitUntil(5_000L) { !shows(clue) && !shows(last) }
    }
}
