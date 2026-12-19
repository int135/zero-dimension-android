package com.example.write.novel

import com.example.ourworld.core.data.ApiError
import org.junit.Assert.*
import org.junit.Test

class NovelTimelineTest {
    private val opening = NovelMaterial("10", 1L, NovelSource.CREATIVE, "任风吹。", speaker = "作者")
    private val scene = NovelMaterial("scene:1", 4L, NovelSource.SCENE, "窗外有人。", place = "木屋",
        conversation = "会话", speaker = "甲")
    private val end = NovelMaterial("15", 8L, NovelSource.CREATIVE, "他抬起头。", speaker = "AI 创作")

    private fun status(expected: Int, action: () -> Any) {
        try {
            action()
            fail("should fail $expected")
        } catch (e: ApiError) { assertEquals(expected, e.status) }
    }

    @Test fun nextChapterStartsAfterLastAcceptedAndExcludesLaterEvents() {
        val first = makeNovelWindow("copy1", null, 4, listOf(opening, scene))
        assertEquals(0L, first.after)
        assertEquals(4L, first.through)
        assertFalse(end in first.materials)
        val saved = NovelChapter("ch1", "门外", "这是成稿", first.after, first.through)
        val second = makeNovelWindow("copy1", saved, 8, listOf(end))
        assertEquals(4L, second.after)
        assertEquals(listOf(end), second.materials)
        assertEquals(saved, second.previous)
        status(409) { makeNovelWindow("copy1", saved, 4, listOf(scene)) }
        status(409) { makeNovelWindow("copy1", null, 4, listOf(opening)) }
    }

    @Test fun removedEditedRenamedOrCrossCopySourcesRejectStalePreview() {
        val preview = makeNovelWindow("copy1", null, 8, listOf(opening, scene, end))
        confirmNovelWindow(preview, preview)
        val changes = listOf(listOf(opening, end), listOf(opening, scene.copy(text = "另一个版本"), end),
            listOf(opening, scene.copy(conversation = "改名"), end))
        for (rows in changes) status(409) { confirmNovelWindow(preview, makeNovelWindow("copy1", null, 8, rows)) }
        status(409) { confirmNovelWindow(preview, makeNovelWindow("copy2", null, 8, listOf(opening, scene, end))) }
        status(409) { confirmNovelWindow(preview.copy(materials = listOf(end)), preview) }
        val accepted = NovelChapter("ch1", "已经写完", "部分已接受", 0L, 4L)
        status(409) { confirmNovelWindow(preview, makeNovelWindow("copy1", accepted, 8, listOf(end))) }
    }

    @Test fun exactTextAndPartsHaveDifferentFingerprintsAndNoSilentTruncation() {
        val one = makeNovelWindow("copy1", null, 4, listOf(scene))
        val edited = makeNovelWindow("copy1", null, 4, listOf(scene.copy(text = "窗外有人。\n ")))
        assertNotEquals(one.token, edited.token)
        val otherPart = makeNovelWindow("copy1", null, 4, listOf(scene.copy(id = "scene:2")))
        assertNotEquals(one.token, otherPart.token)
        status(413) {
            makeNovelWindow("copy1", null, 4, listOf(scene.copy(text = "中".repeat(NOVEL_MAX_TEXT + 1))))
        }
        status(413) {
            makeNovelWindow("copy1", null, (NOVEL_MAX_MATERIALS + 1L), (1L..NOVEL_MAX_MATERIALS + 1L).map {
                scene.copy(seq = it, text = "字")
            })
        }
    }
}
