package com.example.write.contacts

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.feature.ai.CreativeRepository
import com.example.ourworld.feature.ai.CreativeStore
import com.example.write.novel.NovelRepository
import com.example.write.novel.NovelSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The production DB and production readers, two isolated synthetic copies only. No model request. */
@RunWith(AndroidJUnit4::class)
class ContactCanonSqlTest {
    @Test fun sameCopyRoutingAndOlderChapterCutoff() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val store = CreativeStore.get(app)
        val a = store.createChapterCopy("私聊联动_合成A", recall=true)
        val b = store.createChapterCopy("私聊联动_合成B")
        try {
            val roleA = store.saveCharacter(a, null, "阿唯", "合成人物")!!.id
            val roleB = store.saveCharacter(b, null, "阿唯", "同名但不是同一角色")!!.id
            val sql = ContactDatabase(store)
            suspend fun chapter(title: String): String {
                val started = store.startReply(a, null, "开场", false, emptyList(), null, false)
                store.finishReply(a, started, title, true, emptySet(), null, true)
                return started.threadId
            }
            fun dm(copy: String, role: String, text: String) {
                val key = ContactKey(copy, role)
                sql.accept(key, sql.prepare(key, text), ContactTurn(text, "收到吗", text))
            }
            val early = chapter("第一章")
            dm(a, roleA, "古塔合约")
            val late = chapter("第二章")
            dm(a, roleA, "阁楼钥匙")
            dm(b, roleB, "另一本的信")
            sql.draft(ContactKey(a, roleA), "未寄出的草稿")
            val primary = CreativeRepository(store, LocalModelClient(app), store.copies().single { it.id == a })
            val now = primary.continuationSource(late, "继续").facts
            val past = primary.continuationSource(early, "继续").facts
            assertTrue("古塔合约" in now && "阁楼钥匙" in now)
            assertFalse("未寄出的草稿" in now || "另一本的信" in now)
            assertTrue("古塔合约" in past && "阁楼钥匙" !in past)
            assertTrue(store.readableDatabase.contactExchanges(a, recipients = listOf(roleB)).isEmpty())
            val novel = NovelRepository(store)
            val live = novel.load(a).materials
            assertEquals(listOf("收到吗","古塔合约","收到吗","阁楼钥匙"),live.filter { it.source == NovelSource.CONTACT }.map { it.text })
            val stop = live.first { it.text == "古塔合约" }
            val range = novel.windowFor(a, NovelSource.CONTACT, stop.id)
            assertEquals(stop.seq, range.through)
            assertFalse(range.materials.any { it.text == "阁楼钥匙" || it.text == "第二章" })
        } finally {
            store.removeCopy(a)
            store.removeCopy(b)
        }
    }
}
