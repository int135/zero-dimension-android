package com.example.ourworld.feature.ai

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.feature.ai.state.StateResponseParser
import com.example.write.WriteTheme
import com.example.write.localai.*
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.security.cert.Certificate
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.HttpsURLConnection

/** Never calls a provider or reads any personal copy. The real Chat composable, wire decoder and SQLite run on device. */
class QuickContinuationTailTest {
    @get:Rule val compose = createComposeRule()
    private val base get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val ending = "空气里只剩三个人的脚步声，还有许悦那一点藏不住的笑。"
    private val longProse = buildString {
        repeat(68) { appendLine("经过第" + (it + 1) + "扇窗，树影落在空空的教室里。") }
        append("许悦换上白色外套。许悦问：“走吧？”我点点头。\n\n").append(ending)
    }
    private val layout get() = longProse.replace("许悦问：“走吧？”我点点头。", "许悦问：\n\n“走吧？”\n\n我点点头。")
    private val tail get() = "\",\"stateChanges\":[" + JSONObject().put("target","角色:许悦").put("path","/穿着")
        .put("op","set").put("value","白色外套").put("evidence","许悦换上白色外套。") + "]}"
    private fun sse(parts: List<String>, reason: String = "stop"): String = buildString {
        for (part in parts) append("data: ").append(JSONObject().put("choices",JSONArray().put(JSONObject()
            .put("index",0).put("delta",JSONObject().put("content",part))))).append("\n\n")
        append("data: ").append(JSONObject().put("choices",JSONArray().put(JSONObject()
            .put("index",0).put("delta",JSONObject()).put("finish_reason",reason)))).append("\n\ndata: [DONE]\n\n")
    }
    private inner class Fixture(val enabled: Boolean, var wire: String, val roles:Int=1) : AutoCloseable {
        val id=UUID.randomUUID().toString()
        val dir=File(base.cacheDir,"tail-test-"+id).also{check(it.mkdir())}
        val ctx=object: ContextWrapper(base) {
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext():Context=this
            override fun getSharedPreferences(n:String,m:Int)=base.getSharedPreferences("tail-"+id+n,m)
        }
        val store=CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply{isAccessible=true}.newInstance(ctx)
        val copy=runBlocking{store.copies().first()}
        val requests=CopyOnWriteArrayList<JSONObject>()
        val extractions=CopyOnWriteArrayList<JSONObject>()
        val api=ApiChat { object: HttpsURLConnection(URL("https://synthetic.invalid")) {
            val sink=ByteArrayOutputStream()
            override fun getOutputStream()=sink
            override fun getResponseCode()=200
            override fun getInputStream():java.io.InputStream {
                val req=JSONObject(sink.toString("UTF-8"))
                if (req.fixtureIsExtraction()) {
                    extractions += req
                    val sources=req.fixtureCompletedTurns()
                    val changes=JSONArray()
                    if((0 until sources.length()).any { "许悦换上白色外套。" in sources.getJSONObject(it).getString("assistantReply") }) {
                        changes.put(JSONObject().put("target","角色:许悦").put("path","/穿着")
                            .put("op","set").put("value","白色外套"))
                    }
                    return req.fixtureCompleteExtractionReply(runBlocking { store.storyState(copy.id,store.threads(copy.id).lastOrNull()?.id,copy.recall) },changes)
                }
                requests += req; return wire.byteInputStream()
            }
            override fun connect()=Unit
            override fun disconnect()=Unit
            override fun usingProxy()=false
            override fun getCipherSuite()="test"
            override fun getLocalCertificates():Array<Certificate>?=null
            override fun getServerCertificates()=emptyArray<Certificate>()
        } }
        val model=LocalModelClient(ctx,AiProfile(address="https://synthetic.invalid",model="synthetic",enabled=true,hasKey=true),api){_,_->"test"}
        val repo=CreativeRepository(store,model,copy)
        val thread=runBlocking {
            if (roles>0) store.saveCharacter(copy.id,null,"许悦","图书管理员")
            if (roles>1) store.saveCharacter(copy.id,null,"小星","喜欢数学")
            store.setAutoOverview(copy.id,false);store.setStateEnabled(copy.id,enabled)
            val start=store.startReply(copy.id,null,"上文",false,emptyList(),null,false)
            store.finishReply(copy.id,start,"还没下课，他们在走廊等我。",true,emptySet(),null,true)
            repo.saveEditor(LocalAiEditor(start.threadId,"",CreativeInput()))
            start.threadId
        }
        fun checkRequest(){
            assertEquals(if(enabled) 1 else 0,extractions.size)
            val messages=requests.single().getJSONArray("messages")
            assertEquals("承接当前剧情，延续既有设定、人物状态与文风，续写约 ${DEFAULT_CONTINUATION_WORDS} 个中文字，直接输出正文。",
                messages.getJSONObject(messages.length()-1).getString("content"))
            assertEquals(1,messages.getJSONObject(0).getString("content").lineSequence().count{it==MAINLINE_DIALOGUE_LAYOUT})
        }
        override fun close()=store.close()
    }

    @Test fun actualQuickMenuLongInlineTailNeverAppearsInChatOrHistory() {
        val chunks=longProse.chunked(43)+tail.map{it.toString()}
        Fixture(true,sse(chunks)).use { f ->
            val editor=ChatEditor()
            compose.setContent { WriteTheme { Chat(f.repo,editor,{},null,{},{},Modifier,"测试副本",{}) } }
            compose.waitUntil(20000) { compose.onAllNodesWithTag("creative.more").fetchSemanticsNodes().isNotEmpty() && editor.thread==f.thread }
            compose.onNodeWithTag("creative.more").performClick()
            compose.onNodeWithTag("creative.continue").assertIsEnabled().performClick()
            compose.waitUntil(20000) { editor.messages.lastOrNull()?.text?.contains(ending)==true }
            val history=runBlocking { f.repo.history(f.thread).last() }
            assertFalse("orphan protocol leaked into real menu/history",history.text.contains("stateChanges"))
            assertEquals(layout,history.text)
            compose.onNodeWithText(layout).assertExists()
            compose.onAllNodesWithText("stateChanges",substring=true).assertCountEquals(0)
            assertTrue(history.complete); f.checkRequest()
            runBlocking {
                assertEquals("灰色毛衣",JSONObject(f.repo.stateBaseline(f.thread).owners.first().snapshot.json).getString("穿着"))
                f.wire=sse(listOf("随后我们继续前行。"))
                f.repo.ask("继续故事。",f.thread,null).collect{}
                assertEquals(2,f.extractions.size)
                assertEquals("白色外套",JSONObject(f.repo.stateBaseline(f.thread).owners.first().snapshot.json).getString("穿着"))
            }
        }
    }
    @Test fun phaseTwoMetadataNeverAppliedAndOnlyCompletedProseIsExtractedNextTurn() = runBlocking {
        for (truncated in listOf(false,true)) {
            val payload=if(truncated) tail.take(tail.indexOf("\"value\"")+10) else tail
            Fixture(true,sse(longProse.chunked(151)+payload.map{it.toString()},if(truncated)"length" else "stop"),roles=2).use { f ->
                val visible=StringBuilder()
                f.repo.ask(continuationPrompt(1000),f.thread,null,keepDraft=true).collect{ e ->
                    visible.append(e.optString("delta"))
                    assertTrue("every displayed prefix must be story-only",layout.startsWith(visible))
                }
                val saved=f.repo.history(f.thread).last()
                assertEquals(layout,saved.text);assertEquals(layout,visible.toString());assertEquals(!truncated,saved.complete)
                val state=JSONObject(f.repo.stateBaseline(f.thread).owners.first{it.name=="许悦"}.snapshot.json)
                if (truncated) assertFalse(state.has("穿着")) else assertEquals("灰色毛衣",state.getString("穿着"))
                f.checkRequest()
                f.wire=sse(listOf("随后我们走到校门口。"))
                f.repo.ask("下一轮继续。",f.thread,null).collect{}
                val next=JSONObject(f.repo.stateBaseline(f.thread).owners.first{it.name=="许悦"}.snapshot.json)
                if(truncated) {
                    assertEquals("灰色毛衣",next.getString("穿着"))
                    assertEquals(2,f.extractions.size)
                    assertEquals(1,f.extractions.last().fixtureCompletedTurns().length())
                    assertFalse("许悦换上白色外套。" in f.extractions.last().toString())
                } else {
                    assertEquals("白色外套",next.getString("穿着"))
                    assertEquals(2,f.extractions.size)
                }
            }
        }
    }
    @Test fun noMemoryQuickContinuationHidesOrphanWithoutApplyingState() = runBlocking {
        Fixture(false,sse(longProse.chunked(61)+tail.map{it.toString()}),roles=0).use { f ->
            val out=StringBuilder()
            f.repo.ask(continuationPrompt(1000),f.thread,null,keepDraft=true).collect { out.append(it.optString("delta"));assertTrue(layout.startsWith(out)) }
            assertEquals(layout,f.repo.history(f.thread).last().text); f.checkRequest()
            assertFalse(f.requests.single().getJSONArray("messages").getJSONObject(0).getString("content").contains("【状态协议】"))
        }
    }
    @Test fun noMemoryUnsolicitedWholeEnvelopeAndLiteralJson()=runBlocking {
        val msg="许悦说：“没事。”我点了点头。"
        val shaped=JSONObject().put("reply",msg).put("stateChanges",JSONArray()).toString()
        val literal="{\"说明\":\"reply 和 stateChanges 是协议示例\",\"附注\":[]}"
        for ((raw,want) in listOf(shaped to "许悦说：\n\n“没事。”\n\n我点了点头。",literal to literal, (shaped+"\n以上仅是字段示例。") to (shaped+"\n以上仅是字段示例。"))) {
            Fixture(false,sse(raw.map{it.toString()})).use { f ->
                val visible=StringBuilder()
                f.repo.ask(continuationPrompt(1000),f.thread,null,keepDraft=true).collect{
                    visible.append(it.optString("delta"));assertTrue(want.startsWith(visible))
                }
                assertEquals(want,visible.toString());assertEquals(want,f.repo.history(f.thread).last().text)
            }
        }
    }
    @Test fun noMemoryCutOffInsideLeadingReplyKeepsProseButNotThePrefix()=runBlocking {
        val text="能确定的前半句"
        val packet="{\"reply\":\""+text
        for((wire,want) in listOf(sse(packet.chunked(3),"length") to text,
                sse((packet+"\",\"stateCh").chunked(4),"length") to text,
                sse((packet+"\"}").chunked(5),"length") to (packet+"\"}"))) {
            Fixture(false,wire).use { f ->
                val visible=StringBuilder()
                f.repo.ask(continuationPrompt(1000),f.thread,null,keepDraft=true).collect{
                    visible.append(it.optString("delta"));assertTrue(want.startsWith(visible))
                }
                assertEquals(want,visible.toString())
                val saved=f.repo.history(f.thread).last();assertFalse(saved.complete);assertEquals(want,saved.text)
            }
        }
    }
    @Test fun cancellationKeepsConfirmedPendingNarrativeButNeverTheStateTail()=runBlocking {
        val safe="先把书合上。许悦说：“我刚翻到这里"
        Fixture(true,sse(listOf(safe+"\",\"stateChanges\":[{\"target\":\"角色:许悦\"","，未读取。"))).use { f ->
            // Cancel the collector on its first visible chunk; the same accepted SSE frame also
            // contained the held, quoted story fragment. Cancellation must not emit metadata.
            f.repo.ask(continuationPrompt(1000),f.thread,null,keepDraft=true)
                .takeWhile { !it.has("delta") }.collect {}
            val saved=f.repo.history(f.thread).last()
            assertFalse(saved.complete);assertEquals(safe,saved.text)
            assertFalse(JSONObject(f.repo.stateBaseline(f.thread).owners.first().snapshot.json).has("穿着"))
        }
    }
    @Test fun optionalActualLocalQwenDeltaReplay()=runBlocking {
        org.junit.Assume.assumeTrue("Requires the explicit synthetic local Qwen capture",InstrumentationRegistry.getArguments().getString("qwenCapture")=="1")
        val wire=File(base.cacheDir,"zero-quick-qwen.sse").readText()
        val original=File(base.cacheDir,"zero-quick-qwen.txt").readText().replace("\r\n","\n").trimEnd('\n','\r')
        val visible=StringBuilder()
        Fixture(true,wire).use { f ->
            f.repo.ask(continuationPrompt(1000),f.thread,null,keepDraft=true).collect { visible.append(it.optString("delta")) }
            val saved=f.repo.history(f.thread).last()
            assertEquals(original.replace("\n",""),saved.text.trimEnd('\n','\r').replace("\n",""))
            assertEquals(saved.text,visible.toString());assertFalse(saved.complete)
            assertTrue(saved.text.contains("“好啊，”\n\n她微笑着点头，\n\n“不过，"))
            assertTrue(saved.text.contains("“不会的，”\n\n我笑着回应，\n\n“因为和你在一起"))
            assertTrue(saved.text.contains("她摇了摇头，将书轻轻推向一边：\n\n“不读了，"))
            f.checkRequest()
        }
    }
    @Test fun oneOddTurnThenNormalQuickAndShortChatAreIndependentInTheSameThread()=runBlocking {
        Fixture(true,sse((longProse+tail).chunked(13))).use { f ->
            suspend fun turn(text:String,quick:Boolean):String {
                val visible=StringBuilder()
                f.repo.ask(text,f.thread,null,keepDraft=quick).collect{visible.append(it.optString("delta"))}
                val saved=f.repo.history(f.thread).last()
                assertTrue(saved.complete);assertEquals(saved.text,visible.toString());return saved.text
            }
            assertEquals(layout,turn(continuationPrompt(1000),true))
            assertEquals("灰色毛衣",JSONObject(f.repo.stateBaseline(f.thread).owners.first().snapshot.json).getString("穿着"))
            val normal="雨停了。我把伞收起，走过校门。"
            f.wire=sse(JSONObject().put("reply",normal).put("stateChanges",JSONArray()).toString().chunked(2))
            assertEquals(normal,turn(continuationPrompt(1000),true))
            assertEquals("白色外套",JSONObject(f.repo.stateBaseline(f.thread).owners.first().snapshot.json).getString("穿着"))
            val brief="我们明天再见。"
            f.wire=sse(JSONObject().put("reply",brief).put("stateChanges",JSONArray()).toString().chunked(2))
            assertEquals(brief,turn("短句试一轮。",false))
            assertEquals(3,f.requests.size)
            assertEquals(3,f.extractions.size)
            assertTrue(f.repo.history(f.thread).none{it.text.contains("stateChanges")})
            assertEquals("白色外套",JSONObject(f.repo.stateBaseline(f.thread).owners.first().snapshot.json).getString("穿着"))
        }
    }
    @Test fun memoryOnExactDuplicateOrFencedLegacyEnvelopeOnlyDisplaysProse()=runBlocking {
        val body="许悦换上白色外套。"
        val metadata=JSONArray().put(JSONObject().put("target","角色:许悦").put("path","/穿着")
            .put("op","set").put("value","白色外套").put("evidence",body))
        val envelope=JSONObject().put("reply",body).put("stateChanges",metadata).toString()
        for(raw in listOf(body+"\n\n"+envelope,"```json\n"+envelope+"\n```")) {
            Fixture(true,sse(raw.chunked(3))).use { f ->
                val visible=StringBuilder()
                f.repo.ask("接着写。",f.thread,null).collect{visible.append(it.optString("delta"))}
                val last=f.repo.history(f.thread).last()
                assertEquals(body,visible.toString().trimEnd())
                assertEquals(body,last.text.trimEnd());assertTrue(last.complete)
                assertEquals("灰色毛衣",JSONObject(f.repo.stateBaseline(f.thread).owners.first().snapshot.json).getString("穿着"))
                f.wire=sse(listOf("然后我们继续走。"))
                f.repo.ask("下一轮。",f.thread,null).collect{}
                assertEquals("白色外套",JSONObject(f.repo.stateBaseline(f.thread).owners.first().snapshot.json).getString("穿着"))
            }
        }
    }
    @Test fun strictEnvelopeFenceLiteralExamplesAndMalformedArrays() {
        val raw="代码示例及引号不能丢。\n```json\n{\"说明\":\"this\",\"stateChanges\":[\"不是角色状态\"]}\n```\n字段示例 `\",\"stateChanges\":[]}`。不会修改这段。"
        for (s in listOf(raw, "字段说明：\n"+'\u0060'.toString().repeat(3)+"json\n{\"stateChanges\":[]}\n"+'\u0060'.toString().repeat(3)+"\n继续正常的正文。", "例子 {\"说明\":\"x\",\"stateChanges\":[]} 正常。", "英文中带 \"stateChanges\" 的普通句。", "这只是一个行内边界示例：\" , \"stateChanges\" : []}，不是本轮变更。")) {
            val p=StateResponseParser(online=true)
            assertEquals(s,s.map{p.accept(it.toString())}.joinToString("")+p.finish().replyRemainder)
        }
        val parsed=StateResponseParser(true)
        val clean=(ending+tail).map{parsed.accept(it.toString())}.joinToString("")
        val applied=parsed.finish();assertEquals(ending,clean+applied.replyRemainder)
        assertNotNull(applied.changes);assertEquals("角色:许悦",applied.changes!!.single().target)
        assertEquals("白色外套",applied.changes.single().value)
        val pkt=JSONObject().put("reply","她说：\"消息中的\\\"引号\\\"\"，然后离开。").put("stateChanges",JSONArray()).toString()
        val p=StateResponseParser(true); val out=("```json\n"+pkt+"\n```").chunked(2).joinToString(""){p.accept(it)}
        val end=p.finish();assertEquals(JSONObject(pkt).getString("reply"),out+end.replyRemainder);assertEquals(emptyList<Any>(),end.changes)
        val bad=StateResponseParser(true)
        val shown=("她合上书。\"," + "\"stateChanges\":[{\"target\":\"角色:许悦\",\"op\":\"set\"").chunked(2).joinToString(""){bad.accept(it)}
        val stop=bad.finish()
        assertEquals("她合上书。",shown+stop.replyRemainder);assertNull(stop.changes);assertNotNull(stop.problem)
    }
}
