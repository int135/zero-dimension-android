package com.example.ourworld.feature.ai

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.feature.ai.state.*
import com.example.write.WriteTheme
import com.example.write.localai.ApiChat
import com.example.write.localai.AiProfile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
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

/** Real app paths with fictional profiles, exclusively in an isolated DB and fake HTTPS. */
class LegacyMemoryRuleRemovalTest {
    @get:Rule val ui = createComposeRule()
    private val base get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun memoryPanelKeepsFieldsButHasNoRuleEditorEntry() {
        val frame = StateBaseline(StateSchema.characterDefaults(),
            listOf(StateOwner("fictional", "林栀", StateScope.Role, StateSnapshot())))
        ui.setContent {
            WriteTheme { CreativeStatePanel(frame, {}, {}, {}) }
        }
        ui.onNodeWithText("状态字段").assertExists()
        ui.onNodeWithText("林栀").assertExists()
        ui.onNodeWithText("记忆规则").assertDoesNotExist()
    }

    @Test fun legacyRulesStayInDatabaseButNeverAffectEitherRequest() = runBlocking {
        val nonce = UUID.randomUUID().toString()
        val dir = File(base.cacheDir, "retired-memory-rules-" + nonce).also { check(it.mkdir()) }
        val ctx = object : ContextWrapper(base) {
            override fun getNoBackupFilesDir() = dir
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name:String, mode:Int) =
                base.getSharedPreferences("retired-rules-" + nonce + name, mode)
        }
        val store = CreativeStore::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(ctx)
        try {
            val copy = store.copies().first()
            val character = requireNotNull(store.saveCharacter(copy.id, null, "林栀", "学生"))
            val db = store.writableDatabase
            assertTrue(db.queryList("SELECT name FROM sqlite_master WHERE type='table' AND name='creative_memory_rules'") { getString(0) }.isEmpty())
            // Simulate exactly one legacy table on an upgraded installation. Never open personal data.
            db.execSQL("""CREATE TABLE creative_memory_rules(
                id TEXT PRIMARY KEY,copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE,
                character_id TEXT NOT NULL REFERENCES creative_characters(id) ON DELETE CASCADE,
                trigger_text TEXT NOT NULL,operation TEXT NOT NULL,topic TEXT NOT NULL,result TEXT NOT NULL,
                enabled INTEGER NOT NULL,match_type TEXT NOT NULL,clothing_words TEXT NOT NULL)""")
            fun rows() = db.queryList("SELECT id,trigger_text,operation,topic,result,enabled,match_type,clothing_words FROM creative_memory_rules ORDER BY id") {
                listOf(getString(0),getString(1),getString(2),getString(3),getString(4),getInt(5).toString(),getString(6),getString(7))
            }
            val scene = "林栀准备离开教室。"
            db.execSQL("INSERT INTO creative_memory_rules VALUES(?,?,?,?,?,?,?,?,?,?)",
                arrayOf("old-exact",copy.id,character.id,scene.trimEnd('。'),"State","旧规则标记","不应进入模型的固定密语",1,"Exact",""))
            db.execSQL("INSERT INTO creative_memory_rules VALUES(?,?,?,?,?,?,?,?,?,?)",
                arrayOf("old-keyword",copy.id,character.id,"穿","Wear","旧衣物规则标记","旧衣物固定值",1,"Keywords","秘密外套"))
            val before = rows()
            store.setAutoOverview(copy.id,false)
            store.setStateEnabled(copy.id,true)
            val requests = CopyOnWriteArrayList<JSONObject>()
            val api = ApiChat { endpoint ->
                assertEquals("https://synthetic.invalid/chat/completions", endpoint.toString())
                object : HttpsURLConnection(URL("https://synthetic.invalid")) {
                    private val sink=ByteArrayOutputStream()
                    override fun getOutputStream()=sink
                    override fun getResponseCode()=200
                    override fun getInputStream():InputStream {
                        val req=JSONObject(sink.toString("UTF-8"))
                        requests += req
                        return if(req.fixtureIsExtraction()) req.fixtureCompleteExtractionReply(runBlocking { store.storyState(copy.id,store.threads(copy.id).lastOrNull()?.id,copy.recall) })
                        else req.fixtureReply("林栀点点头。")
                    }
                    override fun connect()=Unit
                    override fun disconnect()=Unit
                    override fun usingProxy()=false
                    override fun getCipherSuite()="test"
                    override fun getLocalCertificates():Array<Certificate>?=null
                    override fun getServerCertificates()=emptyArray<Certificate>()
                }
            }
            val model=LocalModelClient(ctx,AiProfile(address="https://synthetic.invalid",model="synthetic",enabled=true,hasKey=true),api){_,_->"test"}
            val repo=CreativeRepository(store,model,copy)
            val input=CreativeInput(true,scene,"")
            repo.ask(input.message(),null,input).collect{}
            val thread=store.threads(copy.id).single().id
            val keyword=CreativeInput(true,"林栀穿秘密外套。","")
            repo.ask(keyword.message(),thread,keyword).collect{}
            val third=CreativeInput(true,"","接着说。")
            repo.ask(third.message(),thread,third).collect{}
            assertEquals(6,requests.size)
            assertEquals(3,requests.count { it.fixtureIsExtraction() })
            for(req in requests) {
                val system=req.fixtureSystem()
                for (retired in listOf("旧规则标记","不应进入模型的固定密语","旧衣物规则标记","旧衣物固定值","本轮按用户设定的场景规则推进")) {
                    assertFalse(retired,retired in system)
                }
            }
            assertEquals(before,rows())
            assertEquals(listOf(input.message(),"林栀点点头。",keyword.message(),"林栀点点头。",third.message(),"林栀点点头。"),repo.history(thread).map{it.text})
        } finally { store.close() }
    }
}

/** Legacy actual local prose captures must stay readable when state generation and prose are separate. */
class ActualLocalStatePlanReplayTest {
    @Test fun actualLegacyQwenProseNeverAppliesItsOwnMetadataAndIsExtractedNextTurn() = runBlocking {
        org.junit.Assume.assumeTrue("Requires untouched local Qwen captures", InstrumentationRegistry.getArguments().getString("qwenPlanCapture")=="1")
        replay("")
    }

    @Test fun actualLegacyExactWireProseOnlyPersistsAfterSeparateHistoricalExtraction() = runBlocking {
        org.junit.Assume.assumeTrue("Requires the exact app-wire local Qwen captures", InstrumentationRegistry.getArguments().getString("qwenPlanExactCapture")=="1")
        replay("qwen-exact-")
    }

    private suspend fun replay(prefix:String) {
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        for(case in listOf("change","no-change")) {
            val changed=case=="change"
            fun capture(stage:String):JSONObject = JSONObject(File(base.cacheDir,prefix+case+"-"+stage+"-response.json").readText(Charsets.UTF_8))
            val proseCapture=capture("prose")
            assertEquals("stop",proseCapture.getString("done_reason"))
            val actualProse=proseCapture.getJSONObject("message").getString("content")
            val oldEnvelope=if(actualProse.trimStart().startsWith("{"))
                JSONObject(actualProse) else JSONObject("{"+actualProse.substringAfter("\n\n{"))
            val expectedBody=oldEnvelope.getString("reply")
            val legacyMetadata=oldEnvelope.getJSONArray("stateChanges")
            val nonce=UUID.randomUUID().toString()
            val dir=File(base.cacheDir,"qwen-plan-replay-"+nonce).also{check(it.mkdir())}
            val ctx=object:ContextWrapper(base) {
                override fun getNoBackupFilesDir()=dir
                override fun getApplicationContext():Context=this
                override fun getSharedPreferences(name:String,mode:Int)=base.getSharedPreferences("qwen-plan-"+nonce+name,mode)
            }
            val store=CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply{isAccessible=true}.newInstance(ctx)
            try {
                val copy=store.copies().first()
                store.saveCharacter(copy.id,null,"林栀","性格安静、喜欢读书的学生")
                store.setStateEnabled(copy.id,true);store.setAutoOverview(copy.id,false)
                val requests=CopyOnWriteArrayList<JSONObject>()
                val api=ApiChat { object:HttpsURLConnection(URL("https://synthetic.invalid")) {
                    private val sink=ByteArrayOutputStream()
                    override fun getOutputStream()=sink
                    override fun getResponseCode()=200
                    override fun getInputStream():InputStream {
                        val req=JSONObject(sink.toString("UTF-8"))
                        requests+=req
                        if(req.fixtureIsExtraction()) {
                            req.fixtureAssertExtractionRequest()
                            if(requests.count{it.fixtureIsExtraction()}==1) {
                                assertEquals(0,req.fixtureCompletedTurns().length())
                                return req.fixtureCompleteExtractionReply(runBlocking { store.storyState(copy.id,store.threads(copy.id).lastOrNull()?.id,copy.recall) })
                            }
                            assertEquals(1,req.fixtureCompletedTurns().length())
                            assertEquals(expectedBody,req.fixtureCompletedTurns().getJSONObject(0).getString("assistantReply").trimEnd())
                            // Synthetic new state generation intentionally removes the retired evidence
                            // property, while the previous actual model prose stays completely untouched.
                            val generated=JSONArray((0 until legacyMetadata.length()).map{i->
                                JSONObject(legacyMetadata.getJSONObject(i).toString()).apply{
                                    remove("evidence")
                                    // The captured legacy envelope used a full-width colon.
                                    // Only these newly synthesized state rows use the canonical
                                    // target; actualProse below remains byte-for-byte untouched.
                                    if(getString("target")=="角色：林栀") put("target","角色:林栀")
                                }})
                            return req.fixtureCompleteExtractionReply(runBlocking { store.storyState(copy.id,store.threads(copy.id).lastOrNull()?.id,copy.recall) },generated)
                        }
                        if(requests.count{!it.fixtureIsExtraction()}>1) return req.fixtureReply("接着写。")
                        // Stream the exact captured model text without rewriting a single character.
                        val sse=buildString {
                            actualProse.chunked(7).forEach { piece ->
                                append("data: ").append(JSONObject().put("choices",JSONArray().put(JSONObject()
                                    .put("delta",JSONObject().put("content",piece))))).append("\n\n")
                            }
                            append("data: ").append(JSONObject().put("choices",JSONArray().put(JSONObject()
                                .put("delta",JSONObject()).put("finish_reason","stop")))).append("\n\ndata: [DONE]\n\n")
                        }
                        return sse.byteInputStream(Charsets.UTF_8)
                    }
                    override fun connect()=Unit
                    override fun disconnect()=Unit
                    override fun usingProxy()=false
                    override fun getCipherSuite()="test"
                    override fun getLocalCertificates():Array<Certificate>?=null
                    override fun getServerCertificates()=emptyArray<Certificate>()
                }}
                val model=LocalModelClient(ctx,AiProfile(address="https://synthetic.invalid",model="capture",enabled=true,hasKey=true),api){_,_->"capture"}
                val repo=CreativeRepository(store,model,copy)
                val original=repo.stateBaseline(null)
                val schema=StateSchema(StateSchema.legacyCharacterDefaults().fields.filter { it.path in (if(changed)
                    setOf("/位置","/穿着","/饮食记录","/正在做的事") else
                    setOf("/位置","/穿着","/饮食记录","/身体状况")) }.map {
                        if(it.path=="/身体状况") it.copy(locked=true) else it
                    })
                repo.saveStateSchema(original.schema,schema)
                val frame=repo.stateBaseline(null)
                val initial=mapOf("/位置" to "图书馆","/穿着" to "蓝外套","/饮食记录" to "[]") +
                    if(changed) mapOf("/正在做的事" to "读书") else mapOf("/身体状况" to "健康")
                repo.saveState(null,frame,frame.owners.single(),initial)
                val live=if(changed) "让林栀换上白色针织衫，吃完苹果，然后合上书开始整理书包。不要切换地点。"
                    else "今天不移动、不换衣服、不吃东西，只谈明天可能会不会去书店、想吃什么。请不要安排实际变化。"
                val visible=StringBuilder()
                repo.ask(live,null,null).collect { event -> visible.append(event.optString("delta")) }
                assertEquals(2,requests.size);assertTrue(requests.first().fixtureIsExtraction())
                assertFalse(requests[1].fixtureIsExtraction())
                val thread=store.threads(copy.id).single().id
                val saved=repo.history(thread).last()
                assertTrue(saved.complete)
                assertEquals(saved.text,visible.toString())
                assertEquals(expectedBody,saved.text.trimEnd())
                assertFalse("legacy protocol leaked to story","stateChanges" in saved.text || "statePlan" in saved.text || saved.text.contains('"'.toString()+"reply"+'"'))
                val before=JSONObject(repo.stateBaseline(thread).owners.single().snapshot.json)
                assertEquals("图书馆",before.getString("位置"))
                assertEquals("蓝外套",before.getString("穿着"))
                assertEquals(0,before.getJSONArray("饮食记录").length())
                if(changed)assertEquals("读书",before.getString("正在做的事"))
                else assertEquals("健康",before.getString("身体状况"))
                repo.ask("下一轮接着聊。",thread,null).collect{}
                assertEquals(4,requests.size)
                assertTrue(requests[2].fixtureIsExtraction())
                assertFalse("stateChanges" in requests[3].fixtureSystem())
                val finalState=JSONObject(repo.stateBaseline(thread).owners.single().snapshot.json)
                assertEquals("图书馆",finalState.getString("位置"))
                assertEquals(if(changed)"白色针织衫" else "蓝外套",finalState.getString("穿着"))
                assertEquals(if(changed)1 else 0,finalState.getJSONArray("饮食记录").length())
                if(changed) {
                    assertEquals("苹果",finalState.getJSONArray("饮食记录").getString(0))
                    assertEquals("整理书包",finalState.getString("正在做的事"))
                    assertFalse(finalState.has("身体状况"))
                } else {
                    assertEquals("健康",finalState.getString("身体状况"))
                    assertFalse(finalState.has("正在做的事"))
                }
                assertFalse(finalState.has("当前状态"))
                assertEquals("接着写。",repo.history(thread).last().text)
                File(base.cacheDir,"legacy-prose-replay-"+prefix+case+"-app-proof.json").writeText(JSONObject()
                    .put("previousModelReply",saved.text).put("beforeNextExtraction",before)
                    .put("newStateFromPreviousCompletedReply",finalState).put("requests",JSONArray(requests)).toString(2),Charsets.UTF_8)
            } finally { store.close() }
        }
    }
}
