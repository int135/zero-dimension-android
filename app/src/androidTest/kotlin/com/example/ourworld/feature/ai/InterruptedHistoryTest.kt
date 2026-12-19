package com.example.ourworld.feature.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.feature.ai.state.StateCommit
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the SQLite boundaries used before prompt construction, without inference. */
@RunWith(AndroidJUnit4::class)
class InterruptedHistoryTest {
    private val store get() = CreativeStore.get(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test fun interruptedPlainTurnIsVisibleButCannotFeedTheNextPrompt() = runBlocking {
        val copy = store.createChapterCopy("history-" + UUID.randomUUID())
        try {
            assertFalse(store.stateEnabled(copy))
            val first = store.startReply(copy, null, "暗号青松", false, emptyList(), null, false)
            val thread = first.threadId
            val cut = store.finishReply(copy, first, "青松后面是", false, emptySet(), null, true)
            val visible = store.history(copy, thread)
            assertEquals(2, visible.size)
            assertFalse(visible.last().complete)
            assertTrue(store.recent(copy, thread, 0).isEmpty())
            assertNull(store.storyTranscript(copy, thread, 0, cut.replyId, 4000))

            val next = store.startReply(copy, thread, "谁在渡口？", false, emptyList(), null, false)
            val done = store.finishReply(copy, next, "小雪在渡口等船。", true, emptySet(), null, true)
            val ids = listOf(next.inputId, done.replyId)
            assertEquals(ids, store.recent(copy, thread, 0).map { it.id })
            assertEquals(ids, store.older(copy, thread, 0, Long.MAX_VALUE).map { it.id })
            assertEquals(ids, store.chapterEnding(copy, thread).map { it.id })
            assertEquals(next.inputId, store.chapterOpening(copy, thread)?.id)
            assertTrue(store.matches(copy, thread, Long.MAX_VALUE, true, listOf("青松")).isEmpty())
            val batch = requireNotNull(store.storyTranscript(copy, thread, 0, done.replyId, 4000))
            assertEquals(done.replyId, batch.through)
            assertTrue("渡口" in batch.text)
            assertFalse("青松" in batch.text)
            assertEquals(4, store.history(copy, thread).size)
        } finally {
            store.removeCopy(copy)
        }
    }

    @Test fun verifiedRecallExcludesInvalidStateFutureThreadsAndOtherCopies() = runBlocking {
        val copy = store.createChapterCopy("recall-" + UUID.randomUUID())
        val other = store.createChapterCopy("other-" + UUID.randomUUID())
        try {
            suspend fun turn(owner: String, name: String): CreativeReplyStart {
                val start = store.startReply(owner, null, name, false, emptyList(), null, false)
                store.finishReply(owner, start, "正本：$name", true, emptySet(), null, true)
                return start
            }
            val earlier = turn(copy, "钟声从桥上传来")
            val current = turn(copy, "钟声渐远")
            turn(copy, "钟声将在结局揭晓")
            turn(other, "钟声在另一副本响起")
            val id = current.threadId
            fun origins(matches: List<CreativeMatch>) = matches.map { it.source.id }.toSet()
            val query = listOf("钟声")
            assertEquals(setOf(id), origins(store.matches(copy, id, Long.MAX_VALUE, false, query)))
            assertEquals(setOf(earlier.threadId, id), origins(store.matches(copy, id, Long.MAX_VALUE, true, query)))

            store.setStateEnabled(copy, true)
            val rejected = store.startReply(copy, id, "未确认的钥匙", false, emptyList(), null, false)
            val invalid = StateCommit(store.storyState(copy, id, true).schema, problem = "测试校验失败")
            store.finishReply(copy, rejected, "钥匙在箱子里。", true, emptySet(), invalid, true)
            assertTrue(store.history(copy, id).last().complete)
            assertEquals("测试校验失败", store.history(copy, id).last().stateProblem)
            assertTrue(store.matches(copy, id, Long.MAX_VALUE, true, listOf("钥匙")).isEmpty())
            // 状态错误不应让下一轮忘掉已完整写出的剧情，远期检索仍只召回确认过的回合。
            assertEquals(listOf("未确认的钥匙", "钥匙在箱子里。"), store.recent(copy, id, 0).takeLast(2).map { it.text })
        } finally {
            store.removeCopy(other)
            store.removeCopy(copy)
        }
    }
}
