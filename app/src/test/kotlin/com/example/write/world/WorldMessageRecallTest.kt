package com.example.write.world

import com.example.ourworld.core.data.ApiError
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WorldMessageRecallTest {
    private val main = WorldPresets.main
    private val room = defaultConversation(main).copy(memoryCycle = 1)
    private val a = WorldRole("叶舟","", "aa")
    private val b = WorldRole("小云","", "bb")
    private val input = WorldInput("拉开门", "早安")
    private val first = WorldTurn("one",main,input.message(),listOf(WorldReply(a.name,"红雨印记",a.id,"伤痕"),
        WorldReply(b.name,"保留的草稿",b.id)),1,"",listOf(a.id,b.id),room.id,input,
        roleStates = mapOf(a.id to """{"穿着":"红雨印记"}"""),memoryCycle=1)
    private val later = first.copy(id="two",tick=2,userText="后来",splitInput=null,replies=listOf(WorldReply(b.name,"后文保留",b.id)),
        roleStates=mapOf(b.id to """{"位置":"后文"}"""))
    private val world = World("A","副本", places = listOf(main), roles=listOf(a,b),turns=listOf(first,later),tick=2,
        savedConversations=listOf(room),usesSavedConversations=true).refreshMemories()

    @Test fun retractOneSpeakerDoesNotRenumberTheOtherAndNeverResurfacesInNextRequest() {
        val changed=world.withoutLine(first.line("A",a.id))
        val turn=changed.turns.first()
        assertEquals(input,turn.splitInput)
        assertEquals("保留的草稿",turn.replies.single().text)
        assertEquals(2,turn.replies.single().materialPart)
        val record=JSONObject(encodeTurn(turn))
        assertNull(sceneReplyAtPart(record,1))
        assertEquals(b.id,sceneReplyAtPart(record,2)?.getString("id"))
        assertEquals(turn,decodeTurn(record.toString(),WorldVisit(1,main,"",first.witnesses),room.id))
        assertTrue(changed.turns.all{it.roleStates.isEmpty()})
        assertTrue(changed.roles.none{it.memory.contains("红雨印记")})
        val request=changed.request("后来呢",null,true).messages.joinToString { it.text }
        assertFalse("红雨印记" in request)
        assertTrue("保留的草稿" in request && "后文保留" in request)
        assertTrue(world.turns.first().roleStates.isNotEmpty())
    }

    @Test fun lastReplyKeepsAuthoredSpeechButFinalPureContinuationVanishes() {
        val withoutA=world.withoutLine(first.line("A",a.id))
        val withoutB=withoutA.withoutLine(first.line("A",b.id))
        assertTrue(withoutB.turns.first().replies.isEmpty())
        assertEquals(input,withoutB.turns.first().splitInput)
        assertTrue(JSONObject(encodeTurn(withoutB.turns.first())).getBoolean("withdrawnReplies"))
        val c=later.copy(userText="",splitInput=null)
        val next=world.copy(turns=listOf(first,c)).withoutLine(c.line("A",b.id))
        assertEquals(listOf(first),next.turns)
        assertEquals(2L,next.tick)
    }

    @Test fun groupProseStyleIsPromptOnlyAndStateInquiryKeepsItsBriefReply() {
        val marker="旁白与对白分段"
        val req=world.request("看看门外",null,true)
        val rule=req.messages.first().text
        assertTrue(marker in rule && "中文双引号" in rule)
        assertTrue("旁白以玩家「我」的第一人称" in rule && "其他人物通常用姓名指代" in rule)
        assertTrue("引号内的对白按真正发言者自然使用我、你等人称" in rule)
        val oldText="轻声：早。"
        val now="我看见叶舟合上书。\n\n“我下节课来找你。”"
        fun parse(text:String):String {
            val obj=JSONObject().put("name",a.name).put("text",text)
            return req.parse(JSONObject().put("replies",org.json.JSONArray().put(obj)).toString()).single().text
        }
        assertEquals(now,parse(now))
        assertEquals(oldText,parse(oldText))
        val inquiry=world.request("叶舟现在穿什么？",a.name,true)
        assertTrue(inquiry.inquiry)
        assertFalse(marker in inquiry.messages.first().text || "旁白以玩家「我」的第一人称" in inquiry.messages.first().text)
    }

    @Test fun retractPlayerRemovesOnlyLinkedTurnNotLaterProseOrOtherRooms() {
        val foreign=first.copy(id="foreign",tick=4,conversationId="other")
        val current=world.copy(turns=listOf(first,later,foreign),tick=4)
        val result=current.withoutLine(first.line("A",null))
        assertEquals(listOf("two","foreign"),result.turns.map{it.id})
        assertEquals(later.replies,result.turns.first().replies)
        assertEquals(foreign,result.turns.last())
        assertEquals(4L,result.tick)
        val line=first.line("A",a.id)
        for (wrong in listOf(line.copy(copy="Z"),line.copy(place="侧室"),line.copy(chat="other"),
            line.copy(turnId="two"),line.copy(tick=2),line.copy(roleId="unknown"))) {
            assertTrue(runCatching {current.withoutLine(wrong)}.exceptionOrNull() is ApiError)
        }
    }
}
