package com.example.write.contacts

import com.example.ourworld.core.data.ApiError
import com.example.ourworld.core.data.LocalModelMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ContactRepositoryTest {
    private val key = ContactKey("copy", "role")
    private val identity = ContactIdentity("小洵", "学天文，会用冷笑话")
    private class Fake : ContactStorage {
        val roles = mapOf(ContactKey("copy","role") to ContactIdentity("小洵","学天文，会用冷笑话"),
            ContactKey("other","different") to ContactIdentity("小洵","另一个人设"))
        val logs = mutableMapOf<ContactKey,MutableList<ContactTurn>>()
        val drafts = mutableMapOf<ContactKey,String>()
        val deleted = mutableSetOf<Pair<ContactKey,String>>()
        override fun copies() = listOf(ContactCopy("copy","甲"), ContactCopy("other","乙"))
        override fun characters(copy: String) = roles.filterKeys { it.copy == copy }.map { ContactRole(it.key.role,it.value.name) }
        override fun chat(key: ContactKey): ContactChat {
            if (!roles.containsKey(key)) throw ApiError(404,"角色已删除")
            return ContactChat(logs[key].orEmpty().toList(),drafts[key].orEmpty())
        }
        override fun draft(key: ContactKey,text: String) { chat(key); drafts[key]=text }
        override fun prepare(key: ContactKey,request: String): ContactContext {
            if ((key to request) in deleted) throw ApiError(409,"已撤回")
            val messages = chat(key).turns
            return ContactContext(roles.getValue(key),messages.takeLast(12),"已约好明天试做关卡",messages.find { it.id == request })
        }
        override fun accept(key: ContactKey,before: ContactContext,turn: ContactTurn) {
            check(logs.getOrPut(key) { mutableListOf() }.add(turn))
            if (drafts[key] == turn.userText) drafts.remove(key)
        }
        override fun delete(key: ContactKey, requestIds: Set<String>): ContactChat {
            val history=chat(key).turns
            if (!history.map { it.id }.containsAll(requestIds)) throw ApiError(409,"已变更")
            requestIds.forEach { deleted.add(key to it) }
            logs[key]?.removeAll { it.id in requestIds }
            return chat(key)
        }
    }
    private suspend fun rejects(code: Int, block: suspend () -> Unit) {
        try { block(); fail("expected error " + code) } catch (e: ApiError) { assertEquals(code,e.status) }
    }
    @Test fun onlyExplicitSendGeneratesAndDoubleDeliveryIsIdempotent() = runBlocking {
        val store = Fake()
        val calls = mutableListOf<List<LocalModelMessage>>()
        val repo = ContactRepository(store) { calls.add(it); "我刚画完星图。" }
        repo.copies(); repo.characters("copy"); repo.open("copy","role"); repo.saveDraft("copy","role","  在干嘛？")
        assertTrue(calls.isEmpty())
        val chat = repo.send("copy","role","  在干嘛？","id")
        assertEquals("  在干嘛？",chat.turns.single().userText)
        assertEquals("",chat.draft)
        assertEquals(chat,repo.send("copy","role","  在干嘛？","id"))
        rejects(409) { repo.send("copy","role","different","id") }
        assertEquals(1,calls.size)
        val prompt = calls.single()
        assertEquals(listOf("system","user"),prompt.map { it.role })
        assertTrue(prompt.first().text.contains("手机通讯软件"))
        assertTrue(prompt.first().text.contains("学天文"))
        assertTrue(prompt.first().text.contains("已约好明天试做关卡"))
        assertEquals("  在干嘛？",prompt.last().text)
    }

    @Test fun cancellationAndProviderFailureNeverPersistPartialOrDuplicateReply() = runBlocking {
        val store=Fake()
        val started=CompletableDeferred<Unit>()
        val never=CompletableDeferred<String>()
        val pending=ContactRepository(store) { started.complete(Unit); never.await() }
        pending.saveDraft("copy","role","你好")
        val job=launch { pending.send("copy","role","你好","stable") }
        started.await()
        rejects(409) { pending.send("copy","role","你好","stable") }
        job.cancelAndJoin()
        assertEquals(ContactChat(emptyList(),"你好"),pending.open("copy","role"))
        val broken=ContactRepository(store) { throw ApiError(503,"丢失连接") }
        rejects(503) { broken.send("copy","role","你好","stable") }
        assertEquals(ContactChat(emptyList(),"你好"),pending.open("copy","role"))
        val retry=ContactRepository(store) { "嗨" }
        val ok=retry.send("copy","role","你好","stable")
        assertEquals(1,ok.turns.size)
        assertEquals("",ok.draft)
    }

    @Test fun withdrawPairsKeepsDraftAndOtherPeerAndPreventsRetry() = runBlocking {
        val store = Fake()
        val calls = mutableListOf<List<LocalModelMessage>>()
        val repo = ContactRepository(store) { calls += it; "answer " + it.last().text }
        repo.send("copy","role","withdrawme","same")
        repo.send("copy","role","keepme","other")
        repo.send("other","different","otherpeer","same")
        repo.saveDraft("copy","role","unsent")
        rejects(409) { repo.delete("copy","role",setOf("same","foreign")) }
        assertEquals(2, repo.open("copy","role").turns.size)
        val deleted=repo.delete("copy","role",setOf("same"))
        assertEquals(listOf("other"),deleted.turns.map { it.id })
        assertEquals("unsent",deleted.draft)
        assertEquals("same",repo.open("other","different").turns.single().id)
        rejects(409) { repo.send("copy","role","withdrawme","same") }
        assertEquals(3,calls.size)
        repo.send("copy","role","next","fresh")
        assertFalse(calls.last().any { "withdrawme" in it.text || "otherpeer" in it.text })
        assertEquals(listOf("other","fresh"),repo.open("copy","role").turns.map { it.id })
        repo.delete("copy","role",setOf("other","fresh"))
        assertTrue(repo.open("copy","role").turns.isEmpty())
    }

    @Test fun withdrawingDuringSamePeerSendIsRejected() = runBlocking {
        val store=Fake()
        val initial=ContactRepository(store) { "old" }
        initial.send("copy","role","old content","old")
        val started=CompletableDeferred<Unit>()
        val finish=CompletableDeferred<String>()
        val pending=ContactRepository(store) { started.complete(Unit); finish.await() }
        val job=launch { pending.send("copy","role","next","next") }
        started.await()
        rejects(409) { initial.delete("copy","role",setOf("old")) }
        finish.complete("done")
        job.join()
        assertEquals(2,initial.open("copy","role").turns.size)
    }

    @Test fun sameCharacterNameInOtherCopyDoesNotShareHistoryOrPersona() = runBlocking {
        val calls=mutableListOf<List<LocalModelMessage>>()
        val repo=ContactRepository(Fake()) { calls += listOf(it); "回音" }
        repo.send("other","different","不同副本的私聊","same")
        repo.saveDraft("other","different","我的新草稿")
        repo.send("copy","role","本副本的信","same")
        repo.send("copy","role","接上一句","next")
        val sent=calls.last()
        assertEquals(listOf("system","user","assistant","user"),sent.map { it.role })
        assertEquals("本副本的信",sent[1].text)
        assertFalse(sent.any { it.text.contains("不同副本的私聊") || it.text.contains("另一个人设") })
        assertEquals("我的新草稿",repo.open("other","different").draft)
        rejects(404) { repo.send("copy","different","越界","x") }
    }

    @Test fun fullSavedPlotKeepsItsEndingBeforeOptionalExcerptsWithoutCrowdingOutCurrentDm() {
        val synopsis = "开篇线索：" + "潮汐记录。".repeat(157) + "结尾：已经改约明天。"
        val latest = ContactTurn("abc", "是昨天吗？", "时间变了。")
        val extras = (1..6).map { "场景/测试：雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨雨$it" }
        val ctx = ContactContext(identity, listOf(latest), synopsis, null, extras)
        val input = "最后约哪天？"
        fun cost(messages: List<LocalModelMessage>) = messages.sumOf {
            com.example.ourworld.feature.ai.estimateCreativeTokens(it.text) + 9
        }
        val roomy = privateMessages(ctx, input)
        val coreCost = cost(privateMessages(ctx.copy(recentCanon = emptyList()), input))
        val exact = privateMessages(ctx, input, coreCost)
        assertTrue(synopsis in roomy.first().text && extras.last() in roomy.first().text)
        assertTrue(synopsis in exact.first().text)
        assertFalse("近期记录" in exact.first().text)
        assertEquals(listOf(latest.userText, latest.reply, input), exact.drop(1).map { it.text })
        val huge = ContactTurn("long", "长".repeat(2200), "信".repeat(1350))
        val withHugeTurn = privateMessages(ctx.copy(recent = listOf(huge)), input)
        assertTrue(synopsis in withHugeTurn.first().text)
        assertEquals(listOf("system", "user"), withHugeTurn.map { it.role })
        val tight = privateMessages(ctx, input, coreCost - 170)
        assertTrue("仅节选末段" in tight.first().text && "结尾：已经改约明天。" in tight.first().text)
        assertFalse("开篇线索" in tight.first().text || "近期记录" in tight.first().text)
        assertTrue(cost(tight) <= coreCost - 170)
        assertEquals(input, tight.last().text)
        val absent = privateMessages(ctx.copy(fullOverview = ""), input)
        assertFalse("全文概要" in absent.first().text)
        assertTrue("近期记录" in absent.first().text)
    }

    @Test fun ordinaryPrivateSendAndDraftDoNotClipLongTextOrReply() = runBlocking {
        val text = "长输入。".repeat(9000) + "输入末尾"
        val out = "\n  " + "长输出。".repeat(8500) + "输出末尾\n"
        val repo = ContactRepository(Fake()) { frames -> assertEquals(text, frames.last().text); out }
        repo.saveDraft("copy","role",text)
        assertEquals(text,repo.open("copy","role").draft)
        assertEquals(ContactTurn("long", text, out),repo.send("copy","role",text,"long").turns.single())
    }

    @Test fun boundedHistoryNeverCutsOrChangesNewestUserMessage() {
        val prior=(1..12).map { ContactTurn(it.toString(),"来".repeat(94)+it,"去".repeat(94)+it) }
        val ctx=ContactContext(identity,prior,"",null)
        val input="你好，今天看哪个星座？"
        val messages=privateMessages(ctx,input,budget=530)
        assertEquals(input,messages.last().text)
        val kept=messages.drop(1).dropLast(1).chunked(2)
        assertTrue(kept.isNotEmpty() && kept.size < prior.size)
        assertEquals(prior.takeLast(kept.size).map { it.userText to it.reply },
            kept.map { it[0].text to it[1].text })
        assertTrue(kept.all { it.map { m -> m.role } == listOf("user","assistant") })
    }
}
