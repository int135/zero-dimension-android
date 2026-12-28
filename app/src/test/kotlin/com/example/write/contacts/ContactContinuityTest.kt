package com.example.write.contacts

import com.example.ourworld.feature.ai.estimateCreativeTokens
import com.example.write.novel.*
import com.example.write.world.*
import org.junit.Assert.*
import org.junit.Test

class ContactContinuityTest {
    private val wei = WorldRole("阿微", "研究生", "A")
    private val yu = WorldRole("小宇", "设计师", "B")
    private val world = World("one", "合成副本", places = listOf("工会"), roles = listOf(wei, yu),
        savedConversations = listOf(WorldConversation("guild", "工会", "会话 1", listOf(wei.id, yu.id), 0)),
        usesSavedConversations = true)
    private val mail = listOf(ContactExchange(20, "B", "小宇", "海报用红色", "好，我来画草图。"),
        ContactExchange(15, "A", "阿微", "明早交换蓝色档案", "约在北门，先别告诉别人。"))
    private fun scene(text: String, target: String? = null) =
        world.request(text, target, online = false) { ids -> mail.filter { it.recipient in ids } }

    @Test fun onlyAnInformedSpeakerGetsThePrivateWordsInAnActualWorldRequest() {
        val meeting = scene("蓝色档案按原计划吗？")
        assertEquals(listOf(wei), meeting.speakers)
        assertTrue("北门" in meeting.messages.last().text)
        assertFalse("红色" in meeting.messages.last().text)
        val notThere = scene("蓝色档案按原计划吗？", "小宇")
        assertFalse("北门" in notThere.messages.last().text)
        assertEquals(listOf(yu), notThere.speakers)
        assertTrue("草图" in notThere.messages.last().text)
    }

    @Test fun noRecipientsOrAmbiguousGroupPreserveOriginalGroupExchange() {
        val ordinary = world.request("大家好", null, false)
        assertEquals(ordinary, scene("大家好"))
        assertEquals(ordinary, world.request("大家好", null, false) { emptyList() })
        val both = scene("阿微和小宇，你们好")
        assertEquals(2, both.speakers.size)
        assertFalse("北门" in both.messages.last().text || "草图" in both.messages.last().text)
    }

    @Test fun selectedPairsAreWholeAttributedChronologicalAndKeepFourRelevantPairs() {
        val long = mail.map { it.copy(me = it.me + "正文".repeat(1200) + "玩家末尾", 
            them = it.them + "回应".repeat(1200) + "收件人末尾") }
        val evidence = contactEvidence(long, "档案", 45)
        assertTrue("仅玩家和对应收件人知情" in evidence && "约定不等于完成" in evidence)
        assertTrue(evidence.indexOf("阿微") in 0 until evidence.indexOf("小宇"))
        assertTrue(long.all { it.me in evidence && it.them in evidence })
        assertEquals(4, contactEvidence((1..6).map { long[0].copy(order=it.toLong(), me="独立标记$it") }, "档案")
            .lines().drop(1).size)
        assertEquals("", contactEvidence(emptyList(), "档案", 500))
    }

    @Test fun cutoffIncludesPrivateChatsInTheirOriginalTurnOrderWithProvenance() {
        val rows = listOf(NovelMaterial("12", 3, NovelSource.CREATIVE, "先遇见。"),
            NovelMaterial("7:0", 4, NovelSource.CONTACT, "发张设计图？", conversation = "与阿微私聊", speaker = "玩家"),
            NovelMaterial("7:1", 5, NovelSource.CONTACT, "明天发给你。", conversation = "与阿微私聊", speaker = "阿微"),
            NovelMaterial("13:1", 6, NovelSource.SCENE, "第二天在教室见面。"))
        val window = makeNovelWindow("copy", null, 5, rows.take(3))
        val body = novelBatches(window, online = true).joinToString()
        assertTrue("通讯软件私聊" in body && "与阿微私聊" in body && "明天发给你" in body)
        assertFalse("在教室见面" in body)
    }
}
