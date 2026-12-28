package com.example.ourworld.feature.ai

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.core.data.LocalModelClient
import com.example.write.localai.*
import java.io.*
import java.net.URL
import java.security.cert.Certificate
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** All data in this test is fictional, in a fresh isolated DB and local HTTPS test double. */
class FullOutboundContextTest {
    private val base get()=InstrumentationRegistry.getInstrumentation().targetContext
    private inner class Fixture:AutoCloseable {
        val id=UUID.randomUUID().toString()
        val dir=File(base.cacheDir,"full-outbound-"+id).also{check(it.mkdir())}
        val ctx=object:ContextWrapper(base) {
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext():Context=this
            override fun getSharedPreferences(n:String,m:Int)=base.getSharedPreferences("full-outbound-"+id+n,m)
        }
        val store=CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply{isAccessible=true}.newInstance(ctx)
        val copy=runBlocking{store.copies().first()}
        val requests=java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
        var rejectContext=false
        val summary="【本段概要】这里是一段完整的本段概要。\n【全文概要】这里是一段完整的全文概要。"
        val api=ApiChat{object:HttpsURLConnection(URL("https://synthetic.invalid")){
            private val sink=ByteArrayOutputStream()
            override fun getOutputStream()=sink
            override fun getResponseCode():Int {
                requests+=JSONObject(sink.toString("UTF-8"))
                return if(rejectContext)400 else 200
            }
            override fun getErrorStream()=JSONObject().put("error",JSONObject().put("code","context_length_exceeded")).toString().byteInputStream()
            override fun getInputStream():InputStream {
                val request=requests.last()
                return if(request.getBoolean("stream")) {
                    val frame=JSONObject().put("choices",JSONArray().put(JSONObject().put("index",0)
                        .put("delta",JSONObject().put("content","继续走。")).put("finish_reason","stop")))
                    ("data: "+frame+"\n\ndata: [DONE]\n\n").byteInputStream()
                } else JSONObject().put("choices",JSONArray().put(JSONObject().put("message",JSONObject()
                    .put("role","assistant").put("content",summary)).put("finish_reason","stop"))).toString().byteInputStream()
            }
            override fun connect()=Unit
            override fun disconnect()=Unit
            override fun usingProxy()=false
            override fun getCipherSuite()="fixture"
            override fun getLocalCertificates():Array<Certificate>?=null
            override fun getServerCertificates()=emptyArray<Certificate>()
        }}
        val model=LocalModelClient(ctx,AiProfile(address="https://synthetic.invalid",model="mock",hasKey=true,enabled=true),api){_,_->"fixture"}
        val sync=SharedPlotSync({store.writableDatabase}){generatePlotPair(model,it)}
        val repo=CreativeRepository(store,model,copy,synopsis=sync)
        val db get()=store.writableDatabase
        suspend fun addTurn(input:String,answer:String,thread:String?=null,complete:Boolean=true):String {
            val start=store.startReply(copy.id,thread,input,false,emptyList(),null,false)
            store.finishReply(copy.id,start,answer,complete,emptySet(),null,false)
            return start.threadId
        }
        fun messages(i:Int)=requests[i].getJSONArray("messages")
        fun contents(i:Int)=(0 until messages(i).length()).map{messages(i).getJSONObject(it).getString("content")}
        override fun close()=store.close()
    }

    @Test fun completeSameThreadHistoryAndLegacyRoleCardsBeyondOldLimitsReallyReachWire()=runBlocking {
        Fixture().use { f->
            assertFalse(f.copy.recall);assertFalse(f.store.autoOverview(f.copy.id))
            val profile="旧版角色设定起点"+"角色甲".repeat(420)+"旧版角色设定终点"
            val role=f.store.saveCharacter(f.copy.id,null,"角色甲","初始简短设定")!!
            f.db.execSQL("UPDATE creative_characters SET profile=? WHERE id=?",arrayOf(profile,role.id))
            val world="世界起点"+"山海".repeat(2500)+"世界终点"
            val style="文风起点"+"细节".repeat(700)+"文风终点"
            f.db.execSQL("UPDATE copies SET prompt=?,writing_style=? WHERE id=?",arrayOf(world,style,f.copy.id))
            val oldIn="开篇原始输入"+"甲".repeat(1600)+"开篇末字"
            val oldOut="开篇完整答复"+"乙".repeat(2100)+"答复末字"
            val thread=f.addTurn(oldIn,oldOut)
            val history=mutableListOf(oldIn,oldOut)
            // Fill a single thread past the former 481-message SQL window without adding any other source.
            f.db.beginTransaction()
            try {
                for(i in 1..245) {
                    val u="用户第"+i+"完整内容";val a="答复第"+i+"完整内容"
                    f.db.insertOrThrow("messages",null,values("thread_id" to thread,"role" to "user","body" to u,"complete" to 1))
                    f.db.insertOrThrow("messages",null,values("thread_id" to thread,"role" to "assistant","body" to a,"complete" to 1))
                    history+=u;history+=a
                }
                f.db.setTransactionSuccessful()
            } finally { f.db.endTransaction() }
            f.addTurn("不得进入请求的未完成输入","不得进入请求的未完成回复",thread,complete=false)
            f.addTurn("其他会话私有输入","其他会话私有回复")
            val live="本轮超长输入头"+"丙".repeat(8000)+"本轮尾标"
            f.repo.ask(live,thread,null,keepDraft=true).collect{}
            assertEquals(1,f.requests.size)
            val content=f.contents(0)
            assertEquals(history,content.drop(1).dropLast(1))
            assertEquals(live,content.last())
            assertTrue(content.first().contains(profile) && content.first().contains(world) && content.first().contains(style))
            assertFalse(content.joinToString().contains("其他会话私有"))
            assertFalse(content.joinToString().contains("不得进入请求的未完成"))
            assertEquals(1,content.first().lineSequence().count{it==MAINLINE_DIALOGUE_LAYOUT})
            assertTrue(content.sumOf(::estimateCreativeTokens)>20_000)
            assertEquals(profile,f.store.characters(f.copy.id).single().profile)
            // Persistence limit remains a different rule: the old stored card survives rejected edit.
            assertTrue(runCatching{f.store.saveCharacter(f.copy.id,role.id,"角色甲",profile)}.exceptionOrNull() is ApiError)
            assertEquals(profile,f.store.characters(f.copy.id).single().profile)
            File(base.cacheDir,"full-outbound-proof.json").writeText(JSONObject().put("messageCount",content.size)
                .put("fullInputEstimated",content.sumOf(::estimateCreativeTokens)).put("oldestUserUnchanged",content[1]==oldIn)
                .put("liveUnchanged",content.last()==live).put("legacyRoleUnchanged",content.first().contains(profile)).toString(2))
        }
    }

    @Test fun selectedLongPlotInputsAreNotTrimmedAndProviderContextErrorIsNotRetried()=runBlocking {
        Fixture().use { f->
            val u="摘要源开头"+"山".repeat(5000)+"原问题结尾"
            val a="正文开头"+"海".repeat(8000)+"原正文结尾"
            val thread=f.addTurn(u,a)
            f.store.setAutoOverview(f.copy.id,true)
            assertTrue(f.sync.sync(f.copy.id,manual=true))
            val focus="仅记录对剧情发展有影响的主要事件及其结果，保留事件之间的因果关系。省略不影响剧情发展的细节动作、表情、环境描写和日常寒暄。"
            assertEquals(1,f.contents(0).first().lineSequence().count { it==focus })
            val body=JSONObject(f.contents(0).last())
            val source=body.getJSONArray("completedTurns").getString(0)
            assertEquals("玩家提交："+u+"\n已完成正文："+a,source)
            f.store.setAutoOverview(f.copy.id,false)
            f.rejectContext=true
            val live="超过模型实际容量的测试"+"字".repeat(9000)
            val before=f.repo.history(thread)
            val error=runCatching{f.repo.ask(live,thread,null,keepDraft=true).collect{}}.exceptionOrNull()
            assertTrue(error is ApiError && error.status==413)
            assertEquals(2,f.requests.size)
            assertEquals(live,f.contents(1).last())
            assertTrue(f.contents(1).contains(u) && f.contents(1).contains(a))
            assertFalse(f.contents(1).first().contains("这里是一段完整的全文概要"))
            assertEquals(before,f.repo.history(thread))
        }
    }

    @Test fun fullChosenLongWritingSourceIsUsableEvenBeyondFormer45000Chars()=runBlocking {
        Fixture().use { f->
            val raw="原书最后一轮起"+"书".repeat(48_000)+"完整尾标"
            val thread=f.addTurn("继续这一章",raw)
            val direction="作者长指示"+"方向".repeat(1500)
            val source=f.repo.continuationSource(thread,direction)
            assertTrue(source.facts.contains(raw))
            val draft=StoryDraft(direction,1000,source=source)
            assertEquals(direction,draft.seed);assertEquals(source.facts,decodeStory(encodeStory(draft)).source!!.facts)
            // The actual production model client gets the full source, not a capped excerpt.
            assertEquals("继续走。",f.repo.generateStoryTurn(StoryPrompt(MAINLINE_WRITING_RULE,source.facts,1000)))
            assertTrue(f.contents(0).last().contains(raw))
        }
    }
}
