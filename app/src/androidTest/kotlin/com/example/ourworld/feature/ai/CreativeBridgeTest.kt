package com.example.ourworld.feature.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.feature.ai.state.StateResponseParser
import com.example.ourworld.feature.ai.state.prepareStateCommit
import com.example.write.workspace.WorkspaceStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic manuscripts only. Exercises the real SQLite helpers and Android JsonReader, not inference. */
@RunWith(AndroidJUnit4::class)
class CreativeBridgeTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = CreativeStore.get(context)

    @Test fun chapterLinksAndUnapprovedDraftsStaySeparate() = runBlocking {
        val workspace = WorkspaceStore(context)
        val book = workspace.importBook("测试-" + UUID.randomUUID(), listOf(
            "出航" to "白帆升起。", "归来" to "小雪上岸。", "秘密" to "不应提前看到的结局",
        ))
        val created = mutableSetOf<String>()
        try {
            val (a, b) = workspace.chapters(book)
            val first = openCreativeChapter(workspace, a.id, store).second.also { created.add(it) }
            val (source, second) = openCreativeChapter(workspace, b.id, store)
            created.add(second)
            assertNotEquals(first, second)
            assertEquals(second, openCreativeChapter(workspace, b.id, store).second)
            assertTrue(source.context().contains("白帆升起。"))
            assertFalse(source.context().contains("不应提前"))
            val pending = workspace.offerDraft(b.id, "港口的钟响了。", second)
            assertEquals(b.body, workspace.chapter(b.id)!!.body)
            assertTrue(workspace.drafts(a.id).isEmpty())
            assertFalse(openCreativeChapter(workspace, b.id, store).first.context().contains("港口"))
            val adopted = workspace.acceptDraft(b.id, pending, b.revision)
            assertTrue(adopted.body.startsWith(b.body))
            assertTrue(adopted.body.endsWith("港口的钟响了。"))
            assertEquals(first, openCreativeChapter(workspace, b.id, store, chosen = first).second)
            assertEquals(first, workspace.chapter(b.id)!!.creativeId)
        } finally {
            workspace.deleteBook(book)
            created.forEach { store.removeCopy(it) }
        }
    }

    @Test fun splitTurnCanUpdateOneRoleThenRestoreBothInputFields() = runBlocking {
        val id = store.createChapterCopy("分栏测试")
        try {
            assertFalse(store.stateEnabled(id))
            val hero = store.saveCharacter(id, null, "小雪", "侦探")!!
            val other = store.saveCharacter(id, null, "小白", "助手")!!
            store.setStateEnabled(id, true)
            val input = CreativeInput(true, "小雪穿上雨衣。", "小白：我先走了。")
            store.saveEditor(id, LocalAiEditor(null, "普通输入草稿", input))
            val baseline = store.storyState(id, null, true)
            val start = store.startReply(id, null, input.message(), true, emptyList(), null, false)
            val packet = """{"reply":"小雪穿上雨衣。","stateChanges":[{"target":"角色:小雪","op":"set","path":"/穿着","value":"雨衣","evidence":"小雪穿上雨衣。"}]}"""
            val parser = StateResponseParser()
            val preview = packet.chunked(3).joinToString("") { parser.accept(it) }
            val parsed = parser.finish()
            val body = preview + parsed.replyRemainder
            assertEquals("小雪穿上雨衣。", body)
            val state = prepareStateCommit(baseline, requireNotNull(parsed.changes), body, input.scene)
            val reply = store.finishReply(id, start, body, true, setOf(hero.id), state, true)
            assertEquals(1, reply.updated)
            val owners = store.storyState(id, start.threadId, true).owners
            assertTrue(owners.single { it.id == hero.id }.snapshot.json.contains("雨衣"))
            assertFalse(owners.single { it.id == other.id }.snapshot.json.contains("雨衣"))
            val restored = store.rollback(id, start.threadId, start.inputId, reply.replyId, store.editor(id), true)
            assertEquals(input, restored.creativeInput)
            assertEquals("普通输入草稿", restored.draft)
            assertTrue(store.history(id, start.threadId).isEmpty())
        } finally {
            store.removeCopy(id)
        }
    }
}
