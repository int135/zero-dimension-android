package com.example.write.workspace

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ManuscriptTest {
    private val initial = Chapter(
        7L, 1L, 2L, "第一章", "序", 0, 0L, 1, "启程", false, 0L, null
    )

    @Test fun unicodeCountAndWhitespace() {
        assertEquals(0, Manuscript.words("  \n\t\u3000\u00A0"))
        assertEquals(4, Manuscript.words("山 海🌊\n。"))
        assertEquals("潮间带", Manuscript.title("  潮间带  "))
        assertThrows(IllegalArgumentException::class.java) { Manuscript.title("  ") }
        assertThrows(IllegalArgumentException::class.java) { Manuscript.title("章".repeat(257)) }
    }

    @Test fun appendOnlySeparatesParagraphsAndEnforcesBounds() {
        assertEquals("甲\n\n乙", Manuscript.insert("甲", "乙"))
        assertEquals("甲\n\n乙", Manuscript.insert("甲\n", "乙"))
        assertEquals("甲\n\n乙", Manuscript.insert("甲\n\n", "乙"))
        assertEquals("乙", Manuscript.insert("", "乙"))
        assertThrows(IllegalArgumentException::class.java) { Manuscript.insert("甲", "  ") }
        assertThrows(IllegalArgumentException::class.java) {
            Manuscript.insert("字".repeat(Manuscript.MAX_BODY), "一")
        }
        assertThrows(IllegalArgumentException::class.java) {
            Manuscript.validate("字", "纲".repeat(20_001))
        }
    }

    @Test fun noOpAutosaveIsFreeAndSignificantEditsKeepCheckpoints() {
        var time = 0L
        val checkpoints = mutableListOf<Boolean>()
        val session = EditingSession(initial, { rev, value, snapshot ->
            checkpoints.add(snapshot)
            initial.copy(body = value.body, revision = rev + 1)
        }, { time })
        assertEquals(initial, session.flush())
        session.type(ManuscriptText("一", initial.outline, false))
        assertEquals(1L, session.flush().revision)
        assertEquals(1L, session.flush().revision)
        session.type(ManuscriptText("二", initial.outline, false))
        time = 1_000
        assertEquals(2L, session.flush().revision)
        time = 190_000
        assertEquals(0L, session.delayMillis())
        session.type(ManuscriptText("三", initial.outline, false))
        assertEquals(3L, session.flush().revision)
        assertEquals(listOf(true, false, true), checkpoints)
    }

    @Test fun failedWriteDoesNotDiscardBufferOrAdvanceRevision() {
        var attempts = 0
        val session = EditingSession(initial, { revision, text, _ ->
            if (attempts++ == 0) throw RevisionConflict()
            initial.copy(revision = revision + 1, body = text.body)
        })
        session.type(ManuscriptText("未覆盖的稿件", initial.outline, false))
        assertThrows(RevisionConflict::class.java) { session.flush() }
        val retried = session.flush()
        assertEquals(1L, retried.revision)
        assertEquals("未覆盖的稿件", retried.body)
    }

    @Test fun pauseAndAutosaveRaceCommitsLatestBuffer() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val log = mutableListOf<String>()
        val session = EditingSession(initial, { revision, text, _ ->
            if (revision == 0L) {
                started.countDown()
                check(release.await(4, TimeUnit.SECONDS))
            }
            log.add(text.body)
            initial.copy(revision = revision + 1, body = text.body)
        })
        session.type(ManuscriptText("初稿", initial.outline, false))
        val writer = thread { session.flush() }
        assertTrue(started.await(4, TimeUnit.SECONDS))
        session.type(ManuscriptText("最终稿", initial.outline, false))
        release.countDown()
        assertEquals("最终稿", session.flush().body)
        writer.join()
        assertEquals(listOf("初稿", "最终稿"), log)
        assertEquals(2L, session.flush().revision)
    }

    @Test fun adoptingADraftFlushesPendingTextBeforeTransform() {
        val session = EditingSession(initial, { rev, text, _ ->
            initial.copy(revision = rev + 1, body = text.body)
        })
        session.type(ManuscriptText("刚刚输入", initial.outline, false))
        session.transform {
            assertEquals(1L, it.revision)
            it.copy(body = Manuscript.insert(it.body, "采纳的续写"), revision = 2)
        }
        assertEquals("刚刚输入\n\n采纳的续写", session.flush().body)
        assertEquals(2L, session.flush().revision)
    }
}
