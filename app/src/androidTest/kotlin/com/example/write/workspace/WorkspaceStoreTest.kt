package com.example.write.workspace

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class WorkspaceStoreTest {
    private val store = WorkspaceStore(InstrumentationRegistry.getInstrumentation().targetContext)
    private val ownBooks = mutableSetOf<Long>()
    private val marker = "临时目录测试-" + UUID.randomUUID()
    private fun book(): Long = store.createBook(marker).also { ownBooks.add(it) }

    @After fun cleanOnlyOurRows() {
        ownBooks.forEach { if (store.book(it) != null) store.deleteBook(it) }
    }

    @Test fun orderedMovesStayInsideBookAndKeepStableIds() {
        val first = book()
        val second = book()
        val v1 = store.volumes(first).single().id
        val v2 = store.createVolume(first, "末卷")
        val v3 = store.volumes(second).single().id
        val a = store.createChapter(v1, "同名", "前文")
        val b = store.createChapter(v1, "同名", "下一章")
        val c = store.createChapter(v2, "尾声", "终")
        assertEquals(a, store.previousChapter(b)?.id)
        assertEquals(b, store.previousChapter(c)?.id)
        assertEquals(listOf(a,b,c), store.chapterIndex(first).map { it.id })
        assertTrue(store.chapterIndex(first).all { it.body.isEmpty() && it.outline.isEmpty() })
        store.moveChapter(a, v1, 1)
        assertEquals(listOf(b,a,c), store.chapters(first).map { it.id })
        store.moveChapter(c, v1, 1)
        assertEquals(listOf(b,c,a), store.chapters(first).map { it.id })
        assertEquals(listOf(0,1,2), store.chapters(first).map { it.position })
        store.moveChapter(b, v2)
        store.moveVolume(v2, 0)
        assertEquals(listOf(b,c,a), store.chapters(first).map { it.id })
        assertNull(store.previousChapter(b))
        assertThrows(IllegalArgumentException::class.java) { store.moveChapter(a, v3) }
        assertTrue(store.chapters(second).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { store.deleteVolume(v1) }
        store.deleteChapter(c)
        store.renameVolume(v2, "序章卷")
        store.renameChapter(a, "开场")
        store.deleteChapter(b)
        store.deleteVolume(v2)
        assertThrows(IllegalArgumentException::class.java) { store.deleteVolume(v1) }
        assertEquals("开场", store.chapters(first).single().title)
        assertEquals(0, store.volumes(first).single().position)
        assertEquals(2, store.book(first)?.wordCount)
    }

    @Test fun draftAcceptanceIsAtomicConflictCheckedAndReversible() {
        val book = book()
        val v = store.volumes(book).single().id
        val id = store.createChapter(v, "开端", "甲")
        val other = store.createChapter(v, "另章")
        val draft = store.offerDraft(id, "乙", "test:copy")
        assertEquals("甲", store.chapter(id)?.body)
        assertEquals("test:copy", store.chapter(id)?.creativeId)
        assertThrows(IllegalStateException::class.java) { store.acceptDraft(other, draft, 0) }
        val saved = store.saveChapter(id, 0, "甲\n丙", "伏笔", true)
        assertThrows(RevisionConflict::class.java) { store.acceptDraft(id, draft, 0) }
        assertEquals(draft, store.drafts(id).single().id)
        val adopted = store.acceptDraft(id, draft, saved.revision)
        assertEquals("甲\n丙\n\n乙", adopted.body)
        assertFalse(adopted.finished)
        assertTrue(store.drafts(id).isEmpty())
        assertThrows(IllegalStateException::class.java) { store.acceptDraft(id, draft, adopted.revision) }
        val restored = store.restoreVersion(id, store.versions(id).first().id, adopted.revision)
        assertEquals("甲\n丙", restored.body)
        assertEquals("伏笔", restored.outline)
        assertTrue(restored.finished)
        assertEquals(adopted.body, store.versions(id).first().body)
        val copy = store.recoverCopy(id, "尚未保存", "注", false)
        assertNotEquals(id, copy)
        assertEquals("尚未保存", store.chapter(copy)?.body)
        assertEquals(restored, store.chapter(id))
        store.offerDraft(id, "尚待采纳")
        store.deleteBook(book)
        assertTrue(store.drafts(id).isEmpty())
        assertTrue(store.versions(id).isEmpty())
        assertNull(store.chapter(id))
        assertTrue(book() > book)
    }

    @Test fun exportRoundTripPreservesDraftsAndBadBatchRollsBack() {
        val snapshot = BookSnapshot(marker, "乙", "叙事", listOf(
            VolumeSnapshot("上", listOf(ChapterSnapshot("始", "海上的100%_雨", "灯塔", true, listOf("续一", "续二")))),
            VolumeSnapshot("下", listOf(ChapterSnapshot("终")))
        ))
        val id = store.importBook(snapshot).also { ownBooks.add(it) }
        assertEquals(snapshot, store.exportBook(id))
        assertEquals(1, store.contents(id, "%_").rows.size)
        assertEquals(1, store.contents(id, "灯塔").rows.size)
        assertEquals(2, store.contents(id, "雨").rows.single().pending)
        val bad = snapshot.copy(volumes = snapshot.volumes + VolumeSnapshot(" ", listOf(ChapterSnapshot("不可写"))))
        assertThrows(IllegalArgumentException::class.java) { store.importBook(bad) }
        assertEquals(listOf(id), store.books().filter { it.title == marker }.map { it.id })
    }

    @Test fun historyLimitAndLongDraftFailureDoNotLoseData() {
        val book = book()
        val id = store.createChapter(store.volumes(book).single().id, "测试")
        repeat(25) { store.saveChapter(id, it.toLong(), "第$it 版", "", false) }
        assertEquals(20, store.versions(id).size)
        val long = "行".repeat(249_999)
        store.saveChapter(id, 25, long, "", false)
        val draft = store.offerDraft(id, "续")
        assertThrows(IllegalArgumentException::class.java) { store.acceptDraft(id, draft, 26) }
        assertEquals(long, store.chapter(id)?.body)
        assertEquals(draft, store.drafts(id).single().id)
    }
}
