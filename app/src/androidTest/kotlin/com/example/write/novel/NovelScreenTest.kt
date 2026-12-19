package com.example.write.novel

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.write.WriteTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NovelScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun cutoffPreviewAndManualAdoptionAreSeparate() {
        val first = NovelMaterial("1", 1L, NovelSource.CREATIVE, "已选对话")
        val future = NovelMaterial("2", 2L, NovelSource.SCENE, "之后的素材")
        val store = object : NovelUiStore {
            @Volatile var accepted: NovelChapter? = null
            override suspend fun copies() = listOf(NovelCopyChoice("copy", "测试副本"))
            override suspend fun book(copyId: String?) = NovelBook("copy", "测试副本",
                listOfNotNull(accepted), listOf(first, future))
            override suspend fun preview(copyId: String, through: Long): NovelWindow {
                assertEquals(1L, through)
                return NovelWindow(copyId, 0, through, listOf(first), "t")
            }
            override suspend fun preview(cutoff: NovelCutoff) = preview(cutoff.copyId, 1L)
            override suspend fun save(window: NovelWindow, title: String, text: String) =
                NovelChapter("accepted", title, text, 0L, window.through).also { accepted = it }
        }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val ui = remember {
                NovelUiController(store, { range, _ ->
                    assertEquals(listOf(first), range.materials)
                    NovelChapterPreview("草稿标题", "草稿正文", 1, 1)
                }, scope, null)
            }
            LaunchedEffect(ui) { ui.start() }
            WriteTheme { NovelContent(ui, {}, {}) }
        }
        compose.onNodeWithTag("novel.materials").performClick()
        compose.onNodeWithText("已选对话").performClick()
        compose.onNodeWithText("之后的素材").assertDoesNotExist()
        assertNull(store.accepted)
        compose.onNodeWithTag("novel.generate").performClick()
        compose.onNodeWithTag("novel.title").performTextReplacement("采纳标题")
        assertNull(store.accepted)
        compose.onNodeWithTag("novel.adopt").performClick()
        compose.onNodeWithText("采纳标题").assertIsDisplayed()
        assertEquals(1L, store.accepted?.through)
    }
}
