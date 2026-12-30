package com.example.ourworld.feature.ai

import android.content.*
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.LocalModelClient
import com.example.write.WriteTheme
import com.example.write.localai.*
import java.io.*
import java.net.URL
import java.security.cert.Certificate
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Inspect synthetic requests from two real composer submissions. No production data/settings, networking or logs. */
class CreativeTwoTurnWireTest {
    @get:Rule val ui=createComposeRule()
    @Test fun neither()=exercise(false,false)
    @Test fun synopsisOnly()=exercise(true,false)
    @Test fun memoryOnly()=exercise(false,true)
    @Test fun synopsisAndMemory()=exercise(true,true)
    @Test fun restartExcludesOldPlotHistoryAndKeywordsButKeepsNewTurns()=exercise(true,true,restart=true)
    @Test fun plainSecondTurnWithoutMemory()=exercise(false,false,plainSecond=true)
    @Test fun plainSecondTurnWithMemory()=exercise(false,true,plainSecond=true)
    @Test fun blankInnerReplyDoesNotCommitOrConsumeDraft()=exercise(false,true,blankInner=true)

    @Test fun cancellingLastTurnEditKeepsHistoryAndTheNextSendAppends()=exercise(false,false,editAction="cancel")
    @Test fun resendingLastTurnEditReplacesOnlyTheTarget()=exercise(false,false,editAction="resend")

    private fun exercise(auto:Boolean,memory:Boolean,plainSecond:Boolean=false,blankInner:Boolean=false,restart:Boolean=false,
                         editAction:String?=null) {
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val nonce=UUID.randomUUID().toString()
        val dir=File(base.cacheDir,"two-turn-fixture-"+nonce).also{check(it.mkdir())}
        val fixture=object:ContextWrapper(base){
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext():Context=this
            override fun getSharedPreferences(name:String,mode:Int)=base.getSharedPreferences("two-turn-"+nonce+"-"+name,mode)
        }
        val ctor=CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply{isAccessible=true}
        val store=ctor.newInstance(fixture)
        val copy=runBlocking{
            val fresh=store.copies().first()
            store.updateCopy(fresh.id,fresh.name,true)
            fresh.copy(recall=true)
        }
        runBlocking {
            store.saveCharacter(copy.id,null,"小林","合成测试的灯塔看守")
            store.setStateEnabled(copy.id,memory);store.setAutoOverview(copy.id,auto)
        }
        val normal=CopyOnWriteArrayList<JSONObject>()
        val summaries=CopyOnWriteArrayList<JSONObject>()
        val extractions=CopyOnWriteArrayList<JSONObject>()
        val marker="合成概述：灯塔门已开启。"
        val answers=listOf("门开了，灯还没有亮。","塔灯已经亮起。小林穿上雨衣。")
        val fake=ApiChat { endpoint ->
            assertEquals("https://fixture.invalid/chat/completions",endpoint.toString())
            object:HttpsURLConnection(URL("https://fixture.invalid")){
                private val sink=ByteArrayOutputStream()
                override fun getOutputStream()=sink
                override fun getResponseCode()=200
                override fun getInputStream():InputStream{
                    val req=JSONObject(sink.toString("UTF-8"))
                    if (req.fixtureIsExtraction()) {
                        extractions += req
                        val sources=req.fixtureCompletedTurns()
                        val generated=linkedMapOf<String,String>()
                        for(i in 0 until sources.length()) {
                            val source=sources.getJSONObject(i)
                            for((path,value,match) in listOf(
                                Triple("/穿着","雨衣","小林穿上雨衣。"),
                                Triple("/动作","折纸鹤","小林正在折纸鹤。")
                            )) {
                                if(match in source.getString("assistantReply") ||
                                    match in source.optString("userScene")) generated[path]=value
                            }
                        }
                        // A genuine state write is staged before the canceled/empty prose; it must roll back.
                        if(blankInner && extractions.size==2) generated["/穿着"]="雨衣"
                        val changes=JSONArray(generated.map{(path,value)->JSONObject()
                            .put("target","角色:小林").put("op","set").put("path",path).put("value",value)})
                        return req.fixtureCompleteExtractionReply(runBlocking { store.storyState(copy.id,store.threads(copy.id).lastOrNull()?.id,true) }, changes)
                    }
                    val body=if(!req.getBoolean("stream")){
                        summaries+=req
                        "【本段概要】灯塔门已开启。\n【全文概要】"+marker
                    } else {
                        normal+=req
                        val prose=answers.getOrNull(normal.size-1) ?: "本轮有纸鹤。"
                        // Test a model that remembers the retired reply/stateChanges shape.
                        // Its metadata must not commit this new turn's state.
                        when {
                            memory && normal.size==2 && !plainSecond -> {
                                val changes=JSONArray().put(JSONObject()
                                    .put("target","角色:小林").put("op","set").put("path","/穿着")
                                    .put("value","雨衣").put("evidence","小林穿上雨衣。"))
                                val reply=if(blankInner) " \n " else prose
                                JSONObject().put("reply",reply).put("stateChanges",changes).toString()
                            }
                            req.optJSONObject("response_format")?.optString("type")=="json_object" -> " ".repeat(prose.length)
                            else -> prose
                        }
                    }
                    if (req.getBoolean("stream")) {
                        fun frame(part:String,stop:Boolean)= "data: "+JSONObject().put("choices",JSONArray().put(JSONObject()
                            .put("delta",JSONObject().put("content",part))
                            .put("finish_reason",if(stop) "stop" else JSONObject.NULL))).toString()+"\n\n"
                        val split=body.length/2
                        return (frame(body.take(split),false)+frame(body.drop(split),true)+"data: [DONE]\n\n").byteInputStream()
                    }
                    return JSONObject().put("choices",JSONArray().put(JSONObject()
                        .put("message",JSONObject().put("role","assistant").put("content",body))
                        .put("finish_reason","stop"))).toString().byteInputStream()
                }
                override fun connect()=Unit
                override fun disconnect()=Unit
                override fun usingProxy()=false
                override fun getCipherSuite()="irrelevant"
                override fun getLocalCertificates():Array<Certificate>?=null
                override fun getServerCertificates()=emptyArray<Certificate>()
            }
        }
        val model=LocalModelClient(fixture,AiProfile(address="https://fixture.invalid",model="test",enabled=true,hasKey=true),fake){_,_->"synthetic"}
        val sync=SharedPlotSync({store.writableDatabase}){generatePlotPair(model,it)}
        val repo=CreativeRepository(store,model,copy,null,sync)
        ui.setContent { WriteTheme { Chat(repo,remember{ChatEditor()},{},null,{},{},Modifier,"合成副本",{}) } }
        val field=ui.onNodeWithTag("creative.input")
        fun submit(text:String) {
            ui.waitUntil(10000){ui.onAllNodes(hasTestTag("creative.input") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
            field.performTextReplacement(text)
            ui.waitUntil(10000){ui.onAllNodes(hasTestTag("creative.send") and isEnabled(),useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithTag("creative.send",useUnmergedTree=true).performClick()
        }
        val first="小林，灯塔的门开了吗？"; val second="那现在灯亮了吗？"
        submit(first)
        ui.waitUntil(10000){ui.onAllNodesWithText(answers[0]).fetchSemanticsNodes().isNotEmpty()}
        if (editAction != null) {
            ui.waitUntil(10000){ui.onAllNodes(hasText("撤回并编辑") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText("撤回并编辑").performClick()
            field.assertTextContains(first)
            val turnId=runBlocking { store.threads(copy.id).single().id }
            val original=runBlocking { repo.history(turnId) }
            assertEquals(2,original.size)
            if (editAction=="cancel") {
                ui.onNodeWithTag("creative.split").performClick()
                field.performTextReplacement("仅供预览的动作。")
                ui.onNodeWithTag("creative.split").performClick()
                field.performTextReplacement("")
                ui.onNodeWithText("取消编辑").assertIsEnabled().performClick()
                ui.onNodeWithText("撤回并编辑").assertIsEnabled()
                ui.onNodeWithTag("creative.send",useUnmergedTree=true).assertIsNotEnabled()
                ui.onNodeWithTag("creative.split").performClick()
                field.assert(hasSetTextAction() and !hasText("仅供预览的动作。"))
                ui.onNodeWithTag("creative.split").performClick()
                assertEquals(original, runBlocking { repo.history(turnId) })
                assertFalse(runBlocking { store.editor(copy.id).creativeInput.hasText })
                assertEquals(1,normal.size)
            }
        }
        submit(second)
        if (editAction=="resend") {
            ui.waitUntil(10000){ui.onAllNodes(hasText("撤回并编辑") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
            val history=runBlocking{repo.history(store.threads(copy.id).single().id)}
            assertEquals(listOf("【我说】\n"+second,answers[1]),history.map{it.text})
            val wire=normal.last().getJSONArray("messages")
            assertEquals(2,wire.length())
            assertFalse(first in wire.toString())
            return
        }
        if (blankInner) {
            ui.waitUntil(10000){ui.onAllNodesWithText("模型没有返回正文",substring=true).fetchSemanticsNodes().isNotEmpty()}
            field.assertTextContains(second)
            assertEquals(2,normal.size)
            assertEquals(2,extractions.size)
            assertTrue("雨衣" in normal.last().fixtureSystem())
            runBlocking {
                val id=store.threads(copy.id).single().id
                assertEquals(2,repo.history(id).size)
                assertEquals(second,store.editor(copy.id).creativeInput.dialogue)
                assertTrue(repo.stateBaseline(id).owners.none { "雨衣" in it.snapshot.json })
            }
            return
        }
        val blank=hasText("正文只有空白",substring=true)
        ui.waitUntil(10000){ui.onAllNodes(hasText(answers[1]) or blank).fetchSemanticsNodes().isNotEmpty()}
        assertFalse("second turn masked by JSON Output (HTTP 200, stop, spaces only)",
            ui.onAllNodes(blank).fetchSemanticsNodes().isNotEmpty())
        if(auto) assertTrue(runBlocking{sync.sync(copy.id)})
        assertEquals(2,normal.size);assertEquals(if(auto) 2 else 0,summaries.size)
        assertEquals(if(memory) 2 else 0,extractions.size)
        if(memory) {
            assertEquals(0,extractions.first().fixtureCompletedTurns().length())
            assertEquals(1,extractions.last().fixtureCompletedTurns().length())
        }
        val a=normal[0].getJSONArray("messages");val b=normal[1].getJSONArray("messages")
        fun roles(ms:JSONArray)=(0 until ms.length()).map{ms.getJSONObject(it).getString("role")}
        fun body(ms:JSONArray,i:Int)=ms.getJSONObject(i).getString("content")
        assertEquals(listOf("system","user"),roles(a))
        assertEquals(listOf("system","user","assistant","user"),roles(b))
        assertEquals(first,JSONObject(body(a,1)).getString("userSpeech"))
        assertEquals("previous user input must retain its exact wire envelope",body(a,1),body(b,1))
        assertEquals(answers[0],body(b,2))
        assertEquals(second,JSONObject(body(b,3)).getString("userSpeech"))
        assertFalse(body(b,0).contains(first));assertFalse(body(b,0).contains(answers[0]));assertFalse(body(b,0).contains(second))
        assertEquals(if(auto) 1 else 0,body(b,0).windowed(marker.length).count{it==marker})
        for(w in normal) {
            val rules = body(w.getJSONArray("messages"),0)
            assertFalse("stateChanges" in rules || RETIRED_PLANNED_NARRATIVE in rules)
            assertEquals(memory,"【当前状态池】" in rules)
            assertEquals(1, rules.lineSequence().count { it == MAINLINE_DIALOGUE_LAYOUT })
            assertTrue(rules.contains(MAINLINE_WRITING_RULE + "\n" + MAINLINE_DIALOGUE_LAYOUT))
            assertFalse(w.has("response_format"));assertFalse(w.has("max_tokens"))
            assertEquals("test",w.getString("model"));assertTrue(w.getBoolean("stream"))
        }
        val history=runBlocking{repo.history(store.threads(copy.id).single().id)}
        if(memory) {
            val baseline=runBlocking{repo.stateBaseline(store.threads(copy.id).single().id)}
            // The completed second prose is not processed until the next actual send.
            assertTrue(baseline.owners.none { "雨衣" in it.snapshot.json })
        }
        assertNull(history.last().stateProblem)
        assertTrue(history.last().complete)
        assertEquals(listOf("【我说】\n"+first,answers[0],"【我说】\n"+second,answers[1]),history.map{it.text})
        if(memory) runBlocking {
            val thread=store.threads(copy.id).single().id
            val third=CreativeInput(split=true,dialogue="继续往前走吧。")
            repo.ask(third.message(),thread,third).collect{}
            assertEquals(3,normal.size)
            assertEquals(3,extractions.size)
            val completed=extractions.last().fixtureCompletedTurns()
            assertEquals(2,completed.length())
            val references = extractions.last().fixtureGenerationData().optJSONArray("overviews")
            assertEquals(auto, marker in references?.toString().orEmpty())
            assertTrue(completed.getJSONObject(completed.length()-1)
                .getString("assistantReply").contains("小林穿上雨衣。"))
            assertFalse(third.dialogue in extractions.last().toString())
            assertTrue(repo.stateBaseline(thread).owners.any{"雨衣" in it.snapshot.json})
        }
        if (restart) runBlocking {
            // 保留共享剧情概要与原文，检查重新开启后的实际请求是否越过起点。
            val thread = store.threads(copy.id).single().id
            store.setStateEnabled(copy.id,false)
            store.setStateEnabled(copy.id,true)
            val fresh = CreativeInput(split=true, scene="小林正在折纸鹤。", dialogue="灯塔那边呢")
            repo.ask(fresh.message(),thread,fresh).collect {}
            val wire = normal.last().getJSONArray("messages")
            assertEquals(0,extractions.last().fixtureCompletedTurns().length())
            assertEquals(2,wire.length())
            for (old in listOf(marker,answers[0],answers[1],"雨衣")) assertFalse(old in wire.toString())
            val more=CreativeInput(split=true,dialogue="继续吧")
            repo.ask(more.message(),thread,more).collect {}
            val next = normal.last().getJSONArray("messages")
            assertTrue("纸鹤" in body(next,0))
            assertTrue("折纸鹤" in body(next,1))
            assertFalse(marker in next.toString())
            assertEquals(10,repo.history(thread).size)
            assertEquals(5,extractions.size)
            assertEquals(5,normal.size)
        }
    }
}
