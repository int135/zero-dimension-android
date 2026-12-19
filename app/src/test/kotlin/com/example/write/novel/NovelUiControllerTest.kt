package com.example.write.novel

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NovelUiControllerTest {
    private val source = NovelMaterial("1", 1, NovelSource.CREATIVE, "开始")
    private val later = NovelMaterial("2", 2, NovelSource.SCENE, "截止点以后")
    private val sample = NovelWindow("copy", 0, 1, listOf(source), "token")

    @Test fun originPreviewDoesNotModelOrSaveUntilExplicitAction() = runBlocking {
        val data = FakeNovelStore()
        var used: NovelWindow? = null
        val origin = NovelCutoff("copy", NovelSource.CREATIVE, "1")
        val ui = NovelUiController(data, { range, _ ->
            used = range
            NovelChapterPreview("开始", "这是草稿", range.materials.size, 1)
        }, this, origin)
        ui.start()
        assertEquals(NovelStage.PREVIEW, ui.stage)
        assertEquals(origin, data.requestedOrigin)
        assertNull(used)
        ui.generate()
        assertEquals(sample, used)
        assertEquals(NovelStage.DRAFT, ui.stage)
        assertTrue(data.saved.isEmpty())
        ui.title = "编辑之后"
        ui.body = "改后的正文"
        ui.save()
        assertEquals(NovelStage.READ, ui.stage)
        assertEquals("改后的正文", data.saved.single().text)
        assertEquals("编辑之后", data.saved.single().title)
        assertEquals(1L, data.saved.single().through)
        assertEquals(listOf(later), ui.book?.materials)
        assertEquals("第 2 章", nextNovelChapterLabel(ui.book))
    }

    @Test fun navigatingAwayRequiresDiscardAndNeverSaves() = runBlocking {
        val data = FakeNovelStore()
        var departed = false
        val ui = NovelUiController(data, { _, _ -> NovelChapterPreview("草稿", "正文", 1, 1) }, this, null)
        ui.start()
        ui.openMaterials()
        ui.preview(1)
        ui.generate()
        ui.beforeExit { departed = true }
        assertFalse(departed)
        assertNotNull(ui.confirmExit)
        ui.dismissExit()
        assertFalse(departed)
        ui.beforeExit { departed = true }
        ui.discard()
        assertTrue(departed)
        assertTrue(data.saved.isEmpty())
    }

    private inner class FakeNovelStore : NovelUiStore {
        var requestedOrigin: NovelCutoff? = null
        val saved = mutableListOf<NovelChapter>()
        override suspend fun copies() = listOf(NovelCopyChoice("copy", "副本"))
        override suspend fun book(copyId: String?) = NovelBook("copy", "副本", saved.toList(), listOf(source, later))
        override suspend fun preview(copyId: String, through: Long): NovelWindow {
            assertEquals(1L, through)
            return sample
        }
        override suspend fun preview(cutoff: NovelCutoff): NovelWindow {
            requestedOrigin = cutoff
            return sample
        }
        override suspend fun save(window: NovelWindow, title: String, text: String) =
            NovelChapter("accepted", title, text, window.after, window.through).also { saved.add(it) }
    }
}
