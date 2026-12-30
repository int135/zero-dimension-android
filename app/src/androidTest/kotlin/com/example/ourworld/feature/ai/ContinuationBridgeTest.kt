package com.example.ourworld.feature.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.feature.ai.state.StateScope
import com.example.write.workspace.WorkspaceStore
import com.example.write.world.WorldDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ContinuationBridgeTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = CreativeStore.get(context)

    private suspend fun turn(copy: String, thread: String?, body: String, complete: Boolean = true): CreativeReplyStart {
        val opened = store.startReply(copy, thread, "然后发生了什么？", false, emptyList(), null, true)
        store.finishReply(copy, opened, body, complete, emptySet(), null, true)
        return opened
    }

    private fun novelProse(count: Int, n: Int) = buildString {
        repeat(count) { append((0x4e10 + ((it + n * 1259) % 13000)).toChar()) }
        append("。")
    }

    @Test fun chapterEntryUsesSameCopyCanonAndAppendsOnlyNewContent() = runBlocking {
        val workspace = WorkspaceStore(context)
        val book = workspace.importBook("续写样本" + UUID.randomUUID(), listOf(
            "一" to "台风夜，阿凛收到一把钥匙。", "二" to "她站在写着弟弟名字的门前。", "三" to "后章节明示答案，不能取用。",
        ))
        val created = mutableListOf<String>()
        try {
            val current = workspace.chapters(book)[1]
            val (chapter, copy) = openCreativeChapter(workspace, current.id, store)
            created += copy
            store.setAutoOverview(copy, true) // This scenario explicitly consumes a saved chapter overview.
            val other = store.createChapterCopy("不同副本").also { created += it }
            turn(other, null, "不同副本的秘密不应发给模型。")
            store.saveCharacter(copy, null, "阿凛", "阿凛是修表匠，只相信看得见的证据。")
            val one = turn(copy, null, "阿凛答应弟弟在灯塔见面。")
            val latest = store.storyChapters(copy).single().latest
            assertTrue(store.saveStoryOverview(copy, one.threadId, latest, latest, "她已经约好去灯塔。"))
            turn(copy, null, "未来会话也不应发给模型。")
            val repo = CreativeRepository(store, LocalModelClient(context, localOnly = true), CreativeCopy(copy, "真实副本", true), chapter)
            val source = repo.continuationSource(one.threadId, "让她敲门。")
            assertTrue("修表匠" in source.facts && "去灯塔" in source.facts && "门前" in source.facts)
            assertFalse("后章节明示答案" in source.facts || "不同副本的秘密" in source.facts || "未来会话" in source.facts)
            val goal = Regex("""本次只写约 (\d+) 个汉字""")
            var calls = 0
            val generated = OneLineWriter(false) { request ->
                assertTrue("灯塔" in request.prompt && "修表匠" in request.prompt)
                novelProse(checkNotNull(goal.find(request.prompt)).groupValues[1].toInt(), ++calls)
            }.write(StoryDraft("让她敲门。", 1000, source = source)) { repo.checkpointStory(one.threadId, it) }
            assertNull(repo.oneLineDraft(null))
            assertEquals(generated, repo.oneLineDraft(one.threadId))
            repo.checkContinuation(generated, one.threadId)
            assertEquals(1000, generated.count)
            val pending = workspace.offerContinuation(chapter.id, generated.body, copy, chapter.revision)
            assertEquals(current.body, workspace.chapter(chapter.id)!!.body)
            val adopted = workspace.acceptDraft(chapter.id, pending, current.revision)
            assertTrue(adopted.body.startsWith(current.body))
            assertTrue(adopted.body.endsWith(generated.body))
            assertTrue(runCatching { workspace.offerContinuation(chapter.id, generated.body, copy, chapter.revision) }.exceptionOrNull() is StoryIssue)
        } finally {
            workspace.deleteBook(book)
            created.forEach { store.removeCopy(it) }
        }
    }

    @Test fun oneLinePlayerRoleSnapshotUsesTheSourceCopyNotTheSelectedCopy() = runBlocking {
        val previous = store.selected()
        val copy = store.createChapterCopy("主角来源 " + UUID.randomUUID())
        val other = store.createChapterCopy("其他副本 " + UUID.randomUUID())
        try {
            store.saveCharacter(copy, null, "同伴", "擅长解谜")
            val card = PlayerRoleCard(name = "晓青", identity = "旅人")
            store.savePlayerRole(copy, card)
            store.savePlayerRole(other, PlayerRoleCard(name = "不同副本的主角"))
            store.select(other)
            val repo = CreativeRepository(store, LocalModelClient(context, localOnly = true), CreativeCopy(copy, "主角来源", false))
            assertEquals(other, store.selected())
            val source = repo.continuationSource(null, "继续旅行。")
            assertEquals(copy, source.copyId)
            assertEquals(card, source.playerRole)
            val draft = decodeStory(encodeStory(StoryDraft("继续旅行。", 1000, source = source)))
            repo.checkContinuation(draft, null)
            store.savePlayerRole(copy, card.copy(name = "阿青"))
            val failure = runCatching { repo.checkContinuation(draft, null) }.exceptionOrNull()
            assertTrue(failure is StoryIssue)
            assertEquals(card, draft.source!!.playerRole)
        } finally {
            store.select(previous)
            store.removeCopy(copy)
            store.removeCopy(other)
        }
    }

    @Test fun autoOverviewAndManualRoleMemoriesRemainIndependentAndSameCopy() = runBlocking {
        val previous = store.selected()
        val copy = store.createAndSelect("概要测试", true)
        val other = store.createChapterCopy("另一副本")
        try {
            val repo = CreativeRepository(store, LocalModelClient(context, localOnly = true), CreativeCopy(copy, "概要测试", true))
            assertFalse(repo.autoOverview())
            assertFalse(repo.stateEnabled())
            assertFalse(store.autoOverview(other))
            assertFalse(store.copies().single { it.id == other }.recall)
            assertFalse(store.stateEnabled(other))
            repo.setAutoOverview(true)
            store.setAutoOverview(other, true)
            assertTrue(repo.autoOverview())
            val a = store.saveCharacter(copy, null, "甲", "负责采购")!!
            val b = store.saveCharacter(copy, null, "乙", "负责修理")!!
            val first = turn(copy, null, "甲和乙已修好船。")
            val anchor = first.threadId
            suspend fun refresh(id: String): Boolean {
                val latest = store.storyChapters(copy).single().latest
                return store.saveStoryOverview(copy, id, latest, latest, "已经修好船。")
            }
            assertEquals(true, repo.autoRefreshOverview(anchor, ::refresh))
            assertNull(repo.autoRefreshOverview(anchor) { fail("fresh summary should not regenerate"); false })
            turn(copy, anchor, "这段回复中断，不能作为剧情。", false)
            assertNull(repo.autoRefreshOverview(anchor) { fail("incomplete turn should not regenerate"); false })
            repo.setAutoOverview(false)
            turn(copy, anchor, "他们在船上找到一枚铜扣。")
            assertNull(repo.autoRefreshOverview(anchor) { fail("off"); false })
            assertTrue(store.autoOverview(other))
            val baseline = repo.stateBaseline(anchor)
            repo.saveState(anchor, baseline, baseline.owners.single { it.id == a.id }, mapOf("/当前状态" to "昨晚值班。"))
            val owners = repo.stateBaseline(anchor).owners.filter { it.scope == StateScope.Role }
            assertTrue(owners.single { it.id == a.id }.snapshot.json.contains("昨晚值班"))
            assertFalse(owners.single { it.id == b.id }.snapshot.json.contains("昨晚值班"))
            assertFalse(repo.stateEnabled())
            // Current chapter summary and raw prose are not substitutes for a saved whole-plot overview.
            assertEquals("", WorldDatabase(store).read().active!!.mainline)
            repo.setAutoOverview(true)
            assertTrue(refresh(anchor))
            val latest = store.storyChapters(copy).single()
            val savedFull = "全文：修好的船已经返航。"
            assertTrue(store.saveStoryTotal(copy, anchor, latest.latest, latest.version(""), savedFull))
            // 尚未合并跨线路概要时，旧版保存的主线正文带有明确来源标注。
            assertEquals("原主线已保存概要（跨线路尚未合并）：\n$savedFull", WorldDatabase(store).read().active!!.mainline)
            turn(other, null, "另一个副本的内容不会串进来。")
            assertFalse("另一个副本" in WorldDatabase(store).read().active!!.mainline)
        } finally {
            store.select(previous)
            store.removeCopy(copy)
            store.removeCopy(other)
        }
    }
}
