package com.example.ourworld.feature.ai

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.feature.ai.state.*
import com.example.write.localai.ApiChat
import com.example.write.localai.AiProfile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.cert.Certificate
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Each fixture uses a fictional role and an isolated SQLite file, never installed personal data. */
class TwoStageStateSafetyTest {
    private val base get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val count=StateField("count","/计数",kind=StateKind.Number)
    private val location=StateField("location","/地点")
    private val locked=StateField("locked","/体况",locked=true)
    private val schema=StateSchema(listOf(count,location,locked))
    private fun change(target:String="角色:林栀",path:String="/计数",value:Any=2)=
        JSONObject().put("target",target).put("path",path).put("op","set").put("value",value)
    private fun extraction(vararg operations:JSONObject)=JSONObject().put("stateChanges",JSONArray(operations.toList())).toString()
    private fun claim(path:String="/计数",value:Any=2,evidence:String="林栀将计数记作2。")=
        change(path=path,value=value).put("evidence",evidence)
    private fun plan(vararg operations:JSONObject)=JSONObject().put("statePlan",JSONArray(operations.toList())).toString()
    private fun prose(body:String,vararg operations:JSONObject)=JSONObject().put("reply",body).put("stateChanges",JSONArray(operations.toList())).toString()

    private inner class Fixture:AutoCloseable {
        val nonce=UUID.randomUUID().toString()
        val dir=File(base.cacheDir,"plan-safety-"+nonce).also{check(it.mkdir())}
        val ctx=object:ContextWrapper(base) {
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext():Context=this
            override fun getSharedPreferences(n:String,m:Int)=base.getSharedPreferences("plan-safety-"+nonce+n,m)
        }
        val store=CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply{isAccessible=true}.newInstance(ctx)
        val copy=runBlocking { store.copies().first() }
        val requests=mutableListOf<JSONObject>()
        var stageOne=extraction()
        var stageOneReason="stop"
        var stageTwo="林栀点点头。"
        var stageTwoReason="stop"
        var onPlan:()->Unit={}
        var onProse:()->Unit={}
        val api=ApiChat { object:HttpsURLConnection(URL("https://synthetic.invalid")){
            private val sink=ByteArrayOutputStream()
            override fun getOutputStream()=sink
            override fun getResponseCode()=200
            override fun getInputStream():InputStream {
                val request=JSONObject(sink.toString("UTF-8"))
                requests+=request
                val isPlan=request.fixtureSystem().contains(FULL_CURRENT_STATE_RULE)
                if(isPlan)onPlan() else onProse()
                val body=if(isPlan)stageOne else stageTwo
                val reason=if(isPlan)stageOneReason else stageTwoReason
                fun item(content:String,finish:String?)=JSONObject().put("choices",JSONArray().put(JSONObject()
                    .put("finish_reason",finish?:JSONObject.NULL)
                    .put(if(request.optBoolean("stream"))"delta" else "message",JSONObject().put("content",content))))
                return if(request.optBoolean("stream")) (body.map { "data: "+item(it.toString(),null)+"\n\n" }.joinToString("")+
                    "data: "+item("",reason)+"\n\ndata: [DONE]\n\n").byteInputStream()
                    else item(body,reason).toString().byteInputStream()
            }
            override fun connect()=Unit
            override fun disconnect()=Unit
            override fun usingProxy()=false
            override fun getCipherSuite()="fixture"
            override fun getLocalCertificates():Array<Certificate>?=null
            override fun getServerCertificates()=emptyArray<Certificate>()
        }}
        val model=LocalModelClient(ctx,AiProfile(address="https://synthetic.invalid",model="mock",hasKey=true,enabled=true),api){_,_->"fixture"}
        val repo=CreativeRepository(store,model,copy)
        suspend fun initialize(fields:StateSchema=schema,manual:Boolean=false) {
            store.saveCharacter(copy.id,null,"林栀","虚构同学")
            store.setStateEnabled(copy.id,true)
            repo.saveStateSchema(repo.stateBaseline(null).schema,fields)
            val frame=repo.stateBaseline(null)
            if(manual) repo.saveState(null,frame,frame.owners.single(),mapOf("/计数" to "1","/地点" to "图书馆","/体况" to "健康","/当前状态" to "隐藏旧概述标记"))
        }
        suspend fun complete(thread:String?,vararg operations:JSONObject):String =
            fixtureCompleteExtractionText(repo.stateBaseline(thread),JSONArray(operations.toList()))
        suspend fun send(text:String,thread:String?=null):String {
            repo.ask(text,thread,null).collect{}
            return thread ?: store.threads(copy.id).last().id
        }
        fun extractRequests()=requests.filter{it.fixtureSystem().contains(FULL_CURRENT_STATE_RULE)}
        fun payload(req:JSONObject=extractRequests().last())=JSONObject(
            req.getJSONArray("messages").getJSONObject(req.getJSONArray("messages").length()-1).getString("content"))
        suspend fun state(thread:String?=null)=JSONObject(repo.stateBaseline(thread).owners.single().snapshot.json)
        override fun close()=store.close()
    }

    @Test fun parserAcceptsOnlyCompleteKnownWritablePlansAndNormalizesUnambiguousTargets() {
        val owner=StateOwner("fiction","林栀",StateScope.Role,StateSnapshot())
        val baseline=StateBaseline(schema,listOf(owner))
        assertEquals(2,parseStatePlan(plan(change(),change("林栀","/地点","操场")),baseline)!!.changes.size)
        val canonical=parseStatePlan(plan(change("角色：林栀")),baseline)!!
        assertEquals(owner.target,canonical.changes.single().target)
        assertEquals(0,parseStatePlan("[]",baseline)!!.changes.size)
        assertEquals(1,parseStatePlan("```json\n"+plan(change())+"\n```",baseline)!!.changes.size)
        val bare=JSONArray().put(change("林栀")).put(change("林栀","/地点","操场")).toString()
        assertEquals(2,parseStatePlan(bare,baseline)!!.changes.size)
        val noOp=change("林栀").apply{remove("op")}
        assertEquals("set",parseStatePlan(JSONArray().put(noOp).toString(),baseline)!!.changes.single().op)
        assertNull(parseStatePlan(plan(noOp),baseline))
        val invalid=listOf(
            JSONArray().put(change("角色:幽灵")).toString(),JSONArray().put(change(path="/体况",value="疲惫")).toString(),
            JSONArray().put(change()).put(noOp).toString(),JSONArray().put(JSONObject(noOp.toString()).apply{remove("value")}).toString(),
            JSONArray().put(JSONObject(noOp.toString()).put("value",JSONObject.NULL)).toString(),
            JSONArray().put(JSONObject(noOp.toString()).put("value","不合格数值")).toString(),
            JSONArray().put("非操作对象").toString(),bare+" trailing",
            plan(change("角色:幽灵")),plan(change(path="/穿着")),plan(change(path="/体况",value="疲惫")),
            plan(change(path="/当前状态",value="旧概述")),plan(change(value="2")),plan(change(),change("林栀")),
            plan(change().put("evidence","尚未发生")),plan(change().put("op","remove")),plan(change()).dropLast(1),
            """{"statePlan":[],"statePlan":[]}""","[{}]", """{"statePlan":[]} trailing"""
        )
        for(raw in invalid) assertNull(raw,parseStatePlan(raw,baseline))
        val collision=StateBaseline(StateSchema(listOf(count,count.copy(id="scene-count",scope=StateScope.Scene))),
            listOf(owner.copy(name="scene"),StateOwner("s","scene",StateScope.Scene,StateSnapshot())))
        assertNull(parseStatePlan(plan(change("scene")),collision))
        assertTrue(mainlineStateSnapshot(StateBaseline(StateSchema(emptyList()),listOf(owner))).isEmpty())
    }

    @Test fun rejectedPlanReportsOnlyFixedNonSensitiveCategories() {
        val owner=StateOwner("fiction","林栀",StateScope.Role,StateSnapshot())
        val baseline=StateBaseline(schema,listOf(owner))
        val hidden="PRIVATE_TEST_MARKER"
        val failures=listOf(
            plan(change(hidden)) to StatePlanIssue.Target,
            plan(change(path="/"+hidden)) to StatePlanIssue.Path,
            plan(change(path="/体况",value=hidden)) to StatePlanIssue.Locked,
            plan(change(),change("林栀")) to StatePlanIssue.Duplicate,
            plan(change(value=hidden)) to StatePlanIssue.Type,
            plan(change().put("op","invalid")) to StatePlanIssue.Operation,
            plan(change()).dropLast(1) to StatePlanIssue.Format,
        )
        for((raw,kind) in failures) {
            val parsed=inspectStatePlan(raw,baseline)
            assertNull(parsed.plan)
            assertEquals(kind,parsed.issue)
            assertFalse(parsed.issue!!.label.contains(hidden))
        }
    }



    @Test fun freshEnabledAlwaysGeneratesRealStoredStateBeforeFirstProseAndRollbackRemovesIt()=runBlocking{
        Fixture().use{f->
            f.initialize()
            f.stageOne=extraction(change(value=1),change(path="/地点",value="图书馆"))
            f.stageTwo="林栀点头。"
            f.onProse={
                assertTrue(runBlocking{f.store.threads(f.copy.id)}.isEmpty())
                val actual=runBlocking{f.state()}
                assertEquals(1,actual.getInt("计数"))
                assertEquals("图书馆",actual.getString("地点"))
                val system=f.requests.last().fixtureSystem()
                assertTrue(system.contains("\"计数\":1"))
                assertFalse(system.contains("stateChanges") || system.contains("statePlan"))
            }
            val thread=f.send("尚未发送的本轮内容")
            assertEquals(2,f.requests.size)
            val request=f.extractRequests().single()
            assertTrue(request.fixtureSystem().contains(FULL_CURRENT_STATE_PROTOCOL))
            assertEquals("json_object",request.getJSONObject("response_format").getString("type"))
            assertFalse(request.getBoolean("stream"))
            assertEquals(0,f.payload().getJSONArray("completedTurns").length())
            assertEquals("尚未发送的本轮内容", f.payload().getJSONObject("currentTurn").getString("text"))
            assertFalse("尚未发送的本轮内容" in f.payload().getJSONArray("completedTurns").toString())
            assertEquals("林栀",f.payload().getJSONArray("roles").getJSONObject(0).getString("name"))
            assertFalse(f.requests.last().has("response_format"))
            assertEquals(1,f.state(thread).getInt("计数"))
            val history=f.repo.history(thread)
            f.repo.rollback(thread,history.first().id!!,history.last().id!!,LocalAiEditor(thread,""))
            assertEquals("{}",f.state(thread).toString())
        }
    }

    @Test fun emptyProfilesInitializeMultipleRolesWithSeparateSubmittedInputAndNoPriorHistory() = runBlocking {
        Fixture().use { f ->
            for (name in listOf("林栀", "叶舟")) f.store.saveCharacter(f.copy.id, null, name, "")
            f.store.setStateEnabled(f.copy.id, true)
            f.stageOne = f.complete(null,
                change("角色:林栀", "/穿着", "白衬衣"),
                change("角色:叶舟", "/穿着", "蓝毛衣"),
                change("角色:叶舟", "/动作", "折纸船"))
            val thread = f.send("本轮未完成的场景")
            f.extractRequests().single().fixtureAssertExtractionRequest()
            val payload = f.payload()
            assertTrue(payload.getJSONArray("completedTurns").length() == 0)
            assertFalse(payload.has("overviews") || payload.has("world"))
            assertEquals("本轮未完成的场景", payload.getJSONObject("currentTurn").getString("text"))
            val states = f.repo.stateBaseline(thread).owners.associate { it.name to JSONObject(it.snapshot.json) }
            assertEquals("白衬衣", states.getValue("林栀").getString("穿着"))
            assertEquals("蓝毛衣", states.getValue("叶舟").getString("穿着"))
            assertEquals("折纸船", states.getValue("叶舟").getString("动作"))
            assertTrue(states.values.all { it.length() == 5 })
            val prose = f.requests.last().fixtureSystem()
            assertTrue("白衬衣" in prose && "蓝毛衣" in prose && "纸船" in prose)
        }
    }

    @Test fun unknownOrMalformedPacketGetsOneFullReplacementBeforeAnyWrite() = runBlocking {
        for (first in listOf(
            """{"stateChanges":[{"target":"角色:林栀","path":"/计数","set":9},{"target":"角色:林栀","path":"/地点","set":"未知"}]}""",
            """{"bad":"PRIVATE_PACKET"}""",
            """{"states":{"角色:林栀":{"/计数":9}}}"""
        )) Fixture().use { f ->
            f.initialize()
            f.stageOne = first
            var called = 0
            f.onPlan = {
                if (++called == 2) {
                    assertEquals("{}",runBlocking { f.state() }.toString())
                    assertTrue(STATE_REPAIR_RULE in f.requests.last().fixtureSystem())
                    assertFalse("PRIVATE_PACKET" in f.requests.last().toString())
                    f.stageOne = """{"states":{"角色:林栀":{"/地点":"木桥北端","/计数":3}}}"""
                }
            }
            f.onProse = {
                assertEquals(3,runBlocking { f.state() }.getInt("计数"))
                assertTrue("木桥北端" in f.requests.last().fixtureSystem())
            }
            val thread = f.send("继续")
            assertEquals(3, f.requests.size)
            assertEquals("木桥北端", f.state(thread).getString("地点"))
        }
    }

    @Test fun repeatedUnknownNeverReachesProseOrHistory() = runBlocking {
        Fixture().use { f ->
            f.initialize()
            f.stageOne = """{"states":{"角色:林栀":{"/地点":"未知","/计数":5}}}"""
            val error = runCatching { f.send("等一下") }.exceptionOrNull()
            assertTrue(error is ApiError && "占位" in error.message.orEmpty())
            assertEquals(2,f.requests.size)
            assertEquals(2,f.extractRequests().size)
            assertEquals("{}",f.state().toString())
            assertTrue(f.store.threads(f.copy.id).isEmpty())
        }
    }

    @Test fun subsequentEnabledTurnsAlwaysGenerateAndUnchangedFieldsPersist()=runBlocking{
        Fixture().use{f->
            f.initialize()
            f.stageOne=extraction(change(value=1),change(path="/地点",value="图书馆"))
            f.stageTwo="林栀在图书馆读书。";val thread=f.send("先写一轮")
            f.stageOne=f.complete(thread,change(value=2))
            f.stageTwo="林栀把书合上。";f.send("第二轮",thread)
            assertEquals(1,f.payload().getJSONArray("completedTurns").length())
            assertEquals(2,f.state(thread).getInt("计数"))
            assertEquals("图书馆",f.state(thread).getString("地点"))
            val versions=f.repo.stateBaseline(thread).owners.map{it.snapshot.version}
            val rows=f.store.writableDatabase.queryList("SELECT COUNT(*) FROM creative_story_state"){getInt(0)}.single()
            f.stageOne=f.complete(thread)
            f.stageTwo="林栀微笑。";f.send("第三轮",thread)
            assertEquals(6,f.requests.size)
            assertEquals(versions,f.repo.stateBaseline(thread).owners.map{it.snapshot.version})
            assertEquals(rows,f.store.writableDatabase.queryList("SELECT COUNT(*) FROM creative_story_state"){getInt(0)}.single())
            assertEquals(2,f.payload().getJSONArray("completedTurns").length())
            assertFalse("第三轮" in f.payload().getJSONArray("completedTurns").toString())
            assertEquals("第三轮", f.payload().getJSONObject("currentTurn").getString("text"))
            assertEquals(2,f.state(thread).getInt("计数"))
            assertEquals("图书馆",f.state(thread).getString("地点"))
            f.store.close()
            assertEquals(2,f.state(thread).getInt("计数"))
            val last=f.repo.history(thread)
            // Remove the second complete turn and its inferred state; first remains.
            f.repo.rollback(thread,last[2].id!!,last.last().id!!,LocalAiEditor(thread,""))
            assertEquals(1,f.state(thread).getInt("计数"))
        }
    }

    @Test fun missingUnchangedExistingFieldBlocksEntireTurnUntilModelReturnsFullState()=runBlocking {
        Fixture().use { f ->
            f.initialize()
            f.stageOne=extraction(change(value=1),change(path="/地点",value="图书馆"))
            f.stageTwo="林栀读书。";val thread=f.send("先写")
            val before=f.repo.stateBaseline(thread)
            val oldHistory=f.repo.history(thread)
            f.stageOne=extraction(change(value=2)) // omits a previously known, unchanged location
            val draft="本轮原始输入"
            f.repo.saveEditor(LocalAiEditor(thread,draft,CreativeInput()))
            val error=runCatching{f.repo.ask(draft,thread,null).collect{}}.exceptionOrNull() as? ApiError
            assertEquals(422,error?.status)
            assertTrue(error?.message.orEmpty().contains("缺少必填状态字段 1 项"))
            assertTrue(error?.message.orEmpty().contains("角色:林栀 /地点"))
            assertEquals(4,f.requests.size)
            assertEquals(before,f.repo.stateBaseline(thread));assertEquals(oldHistory,f.repo.history(thread))
            assertEquals(draft,f.repo.editor().draft)
            f.stageOne=f.complete(thread,change(value=2))
            f.stageTwo="继续读书。";f.send(draft,thread)
            assertEquals(2,f.state(thread).getInt("计数"))
            assertEquals("图书馆",f.state(thread).getString("地点"))
            assertEquals(6,f.requests.size)
        }
    }

    @Test fun completeMainlineSharedSceneAndCustomFieldsRefreshAfterSchemaEdit()=runBlocking {
        Fixture().use { f ->
            val shared=StateField("door","/门打开",scope=StateScope.Scene,kind=StateKind.Flag)
            val fields=StateSchema(listOf(count,locked,shared))
            f.initialize(fields)
            val frame=f.repo.stateBaseline(null)
            val role=frame.owners.single{it.scope==StateScope.Role}
            f.repo.saveState(null,frame,role,mapOf("/体况" to "健康"))
            f.stageOne=extraction(change(value=2),change("scene","/门打开",true))
            f.stageTwo="林栀推开门。"
            val thread=f.send("先写")
            val first=f.repo.stateBaseline(thread)
            assertEquals(2,JSONObject(first.owners.single{it.scope==StateScope.Role}.snapshot.json).getInt("计数"))
            assertTrue(JSONObject(first.owners.single{it.scope==StateScope.Scene}.snapshot.json).getBoolean("门打开"))
            val nextFields=StateSchema(listOf(locked,shared.copy(locked=true),StateField("notes","/心情")))
            f.repo.saveStateSchema(first.schema,nextFields)
            val next=f.repo.stateBaseline(thread)
            assertEquals(listOf("角色:林栀" to "/心情"),requiredCurrentStateFields(next))
            f.stageOne=extraction(change(path="/心情",value="愉快"))
            f.stageTwo="林栀微笑。";f.send("再写",thread)
            val system=f.extractRequests().last().fixtureSystem()
            assertFalse("/计数" in system)
            val updated=f.repo.stateBaseline(thread)
            val values=JSONObject(updated.owners.single{it.scope==StateScope.Role}.snapshot.json)
            assertFalse(values.has("计数"));assertEquals("愉快",values.getString("心情"))
            assertEquals("健康",values.getString("体况"))
            assertTrue(JSONObject(updated.owners.single{it.scope==StateScope.Scene}.snapshot.json).getBoolean("门打开"))
        }
    }

    @Test fun firstEnableExistingHistoryUsesRoleCardsAndCompletedStoryWithoutEvidenceGate()=runBlocking{
        Fixture().use{f->
            f.store.saveCharacter(f.copy.id,null,"林栀","虚构同学，喜欢读书")
            f.stageTwo="林栀读书。";val thread=f.send("旧故事一")
            f.stageTwo="林栀收好书包。";f.send("旧故事二",thread)
            assertEquals(2,f.requests.size)
            f.store.setStateEnabled(f.copy.id,true)
            f.repo.saveStateSchema(f.repo.stateBaseline(thread).schema,schema)
            f.stageOne=f.complete(thread,change(value=7).put("evidence","不再要求逐字证据"))
            f.stageTwo="林栀微笑。";f.send("本轮待写",thread)
            val payload=f.payload()
            assertEquals(2,payload.getJSONArray("completedTurns").length())
            assertTrue(payload.toString().contains("虚构同学，喜欢读书"))
            assertFalse("本轮待写" in payload.getJSONArray("completedTurns").toString())
            assertEquals("本轮待写", payload.getJSONObject("currentTurn").getString("text"))
            assertFalse(payload.has("overviews"))
            assertEquals(7,f.state(thread).getInt("计数"))
        }
    }

    @Test fun invalidSchemaTargetLockedDuplicateOrTruncatedPacketKeepsDraftAndNoState()=runBlocking{
        val invalid=listOf(
            extraction(change(target="角色:幽灵")) to "stop",
            extraction(change(path="/不存在")) to "stop",
            extraction(change(path="/体况",value="疲惫")) to "stop",
            extraction(change(value="不是数字")) to "stop",
            extraction(change(),change()) to "stop",
            extraction(change()) to "length")
        for((packet,reason)in invalid)Fixture().use{f->
            f.initialize()
            val draft="草稿保留"
            f.repo.saveEditor(LocalAiEditor(null,draft,CreativeInput()))
            f.stageOne=packet;f.stageOneReason=reason
            val error=runCatching{f.repo.ask(draft,null,null).collect{}}.exceptionOrNull()
            assertTrue(error is ApiError)
            assertEquals(if ("不是数字" in packet) 2 else 1, f.requests.size)
            assertTrue(f.store.threads(f.copy.id).isEmpty())
            assertEquals("{}",f.state().toString())
            assertEquals(draft,f.repo.editor().draft)
        }
    }

    @Test fun firstProseFailureCancelsStagedInitializationAndRetainsDraft()=runBlocking{
        Fixture().use{f->
            f.initialize()
            val draft="初始草稿"
            f.repo.saveEditor(LocalAiEditor(null,draft,CreativeInput()))
            f.stageOne=f.complete(null,change(value=2))
            f.stageTwo=prose("  ")
            f.onProse={assertEquals(2,runBlocking{f.state()}.getInt("计数"))}
            assertTrue(runCatching{f.repo.ask(draft,null,null).collect{}}.exceptionOrNull() is ApiError)
            assertEquals(2,f.requests.size)
            assertTrue(f.store.threads(f.copy.id).isEmpty())
            assertEquals("{}",f.state().toString())
            assertEquals(draft,f.repo.editor().draft)
            f.stageTwo = "林栀点头。"
            val retry = f.send(draft)
            assertEquals(2, f.state(retry).getInt("计数"))
            assertEquals(2, f.repo.history(retry).size)
        }
    }

    @Test fun stoppingBetweenStateAndProseDiscardsOnlyTheTemporaryValues() = runBlocking {
        Fixture().use { f ->
            f.initialize(manual = true)
            f.stageOne = f.complete(null,change(value = 9))
            val draft = "未发送的草稿"
            f.repo.saveEditor(LocalAiEditor(null, draft, CreativeInput()))
            f.repo.ask(draft, null, null).first {
                it.optString("recoveryNotice").contains("正在生成正文")
            }
            assertEquals(1, f.requests.size)
            assertEquals(1, f.state().getInt("计数"))
            assertEquals(draft, f.repo.editor().draft)
            assertTrue(f.store.threads(f.copy.id).isEmpty())
            val thread = f.send(draft)
            assertEquals(9, f.state(thread).getInt("计数"))
        }
    }

    @Test fun interruptedProseKeepsPartialTextButDiscardsGeneratedStateAndNextCallRegenerates()=runBlocking{
        Fixture().use{f->
            f.initialize()
            f.stageOne=f.complete(null,change(value=1))
            f.stageTwo="林栀完成第一轮。";val thread=f.send("第一轮")
            f.stageOne=f.complete(thread,change(value=2))
            f.stageTwo="未完成的第二轮正文";f.stageTwoReason="length"
            f.onProse={assertEquals(2,runBlocking{f.state(thread)}.getInt("计数"))}
            f.send("第二轮",thread)
            assertFalse(f.repo.history(thread).last().complete)
            assertEquals(1,f.state(thread).getInt("计数"))
            f.onProse={}
            f.stageOne=f.complete(thread,change(value=3))
            f.stageTwo="完整第三轮";f.stageTwoReason="stop"
            f.send("第三轮",thread)
            assertEquals(3,f.state(thread).getInt("计数"))
            assertFalse(f.payload().toString().contains("未完成的第二轮正文"))
            assertEquals(3,f.extractRequests().size)
        }
    }

    @Test fun activeGeneratedSnapshotCannotContaminateManualEditOrOtherChapter()=runBlocking{
        Fixture().use{f->
            f.initialize(manual=true)
            f.stageOne=f.complete(null,change(value=2))
            f.stageTwo="第一轮完整正文";val thread=f.send("第一轮")
            val before=f.repo.stateBaseline(thread)
            f.stageOne=f.complete(thread,change(value=9))
            f.stageTwo="本轮没有完整";f.stageTwoReason="length"
            f.onProse={runBlocking{
                val staged=f.repo.stateBaseline(thread)
                assertEquals(9,JSONObject(staged.owners.single().snapshot.json).getInt("计数"))
                assertFalse(JSONObject(f.repo.stateBaseline(null).owners.single().snapshot.json).has("计数"))
                val failure=runCatching{f.repo.saveState(thread,staged,staged.owners.single(),mapOf("/地点" to "操场"))}.exceptionOrNull()
                assertEquals(409,(failure as? ApiError)?.status)
            };Unit}
            f.send("第二轮",thread)
            assertEquals(JSONObject(before.owners.single().snapshot.json).getInt("计数"),f.state(thread).getInt("计数"))
            assertEquals("图书馆",f.state(thread).getString("地点"))
        }
    }

    @Test fun rollbackInvalidatesDependentLaterChapterStateWithoutDeletingItsRawStory()=runBlocking{
        for(recall in listOf(false,true))Fixture().use{f->
            f.initialize()
            f.store.updateCopy(f.copy.id,f.copy.name,recall)
            val repo=CreativeRepository(f.store,f.model,f.copy.copy(recall=recall))
            f.stageOne=fixtureCompleteExtractionText(repo.stateBaseline(null),JSONArray().put(change(value=1)));f.stageTwo="前章完整正文。"
            repo.ask("前章",null,null).collect{}
            val prior=f.store.threads(f.copy.id).single().id
            val old=repo.history(prior)
            f.stageOne=fixtureCompleteExtractionText(repo.stateBaseline(null),JSONArray().put(change(value=2)));f.stageTwo="后章完整正文。"
            repo.ask("后章",null,null).collect{}
            val later=f.store.threads(f.copy.id).last().id
            assertEquals(2,JSONObject(repo.stateBaseline(later).owners.single().snapshot.json).getInt("计数"))
            repo.rollback(prior,old.first().id!!,old.last().id!!,LocalAiEditor(prior,""))
            assertEquals("后章完整正文。",repo.history(later).last().text)
            val restored=JSONObject(repo.stateBaseline(later).owners.single().snapshot.json)
            if(recall)assertFalse(restored.has("计数")) else assertEquals(2,restored.getInt("计数"))
        }
    }

    @Test fun changingProfileAfterFirstVisibleProseKeepsBodyButDoesNotConfirmStaleState()=runBlocking{
        Fixture().use{f->
            f.initialize()
            f.stageOne=f.complete(null,change(value=2))
            f.stageTwo="林栀完成正文。"
            var changed=false
            var done=false
            val failure=runCatching { f.repo.ask("继续",null,null).collect{event->
                if(event.optBoolean("done")) done=true
                if(event.has("delta")&&!changed){
                    changed=true
                    val role=f.store.characters(f.copy.id).single()
                    f.store.saveCharacter(f.copy.id,role.id,role.name,"生成期间已修改的角色设定")
                }
            } }.exceptionOrNull()
            val thread=f.store.threads(f.copy.id).single().id
            assertTrue(changed)
            assertTrue(failure is ApiError && failure.status == 409)
            assertFalse(done)
            val draft=f.repo.history(thread).last()
            assertEquals(f.stageTwo,draft.text)
            assertFalse(draft.complete)
            assertEquals(failure?.message,draft.stateProblem)
            assertTrue(f.store.recent(f.copy.id,thread,0L).isEmpty())
            assertEquals("{}",f.state(thread).toString())
        }
    }

    @Test fun processReopenClearsOnlyOrphanedSnapshotAttemptAndPreservesManualValue()=runBlocking{
        Fixture().use{f->
            f.initialize(manual=true)
            val baseline=f.repo.stateBaseline(null)
            val guard=StatePlanGuard(baseline,0,requireNotNull(f.store.memoryCycle(f.copy.id)),f.copy.recall,
                f.store.overviewReset().version,false,f.store.contactRevision(f.copy.id),f.store.plotCopy())
            val work=f.store.prepareGeneratedState(f.copy.id,null,guard)
            f.store.stageGeneratedState(f.copy.id,null,guard,work,listOf(StatePlanChange("角色:林栀","/计数","set",9),
                StatePlanChange("角色:林栀","/地点","set","图书馆")))
            assertEquals(9,f.state().getInt("计数"))
            assertTrue(f.store.threads(f.copy.id).isEmpty())
            f.store.close()
            // The pending generated rows were discarded; the older manual pending
            // record is not linked to the abandoned attempt.
            assertEquals(1,f.state().getInt("计数"))
            assertEquals("健康",f.state().getString("体况"))
        }
    }

    @Test fun switchingSchemaMemoryOrCopyOrEditingRoleDuringGenerationRejectsStaleSnapshot()=runBlocking{
        for(action in 0..3)Fixture().use{f->
            f.initialize()
            val draft="原始草稿"
            f.repo.saveEditor(LocalAiEditor(null,draft,CreativeInput()))
            f.stageOne=f.complete(null,change())
            f.onPlan={runBlocking{
                when(action){
                    0->f.repo.saveStateSchema(schema,StateSchema(listOf(location,locked)))
                    1->f.store.setStateEnabled(f.copy.id,false)
                    2->f.store.createAndSelect("其他副本",false)
                    else->{val role=f.store.characters(f.copy.id).single()
                        f.store.saveCharacter(f.copy.id,role.id,role.name,"用户更改角色设定")}
                }
            };Unit}
            val result=runCatching{f.repo.ask(draft,null,null).collect{}}
            assertEquals(409,(result.exceptionOrNull() as? ApiError)?.status)
            assertEquals(1,f.requests.size)
            assertTrue(f.store.threads(f.copy.id).isEmpty())
            assertFalse(f.state().has("计数"))
            assertEquals(draft,f.repo.editor().draft)
        }
    }

    @Test fun zeroOrReadOnlyFieldsStillRequireStructuredEmptyStateAndMemoryOffOneRequest()=runBlocking{
        for(fields in listOf(StateSchema(emptyList()),StateSchema(listOf(locked))))Fixture().use{f->
            f.initialize(fields)
            val native=JSONObject(currentStateSchema(f.repo.stateBaseline(null),fullSnapshot=true)).getJSONObject("properties").getJSONObject("states")
            assertEquals(0,native.getJSONArray("required").length())
            f.stageOne=extraction()
            f.send("继续")
            assertEquals(2,f.requests.size)
            assertEquals(1,f.extractRequests().size)
        }
        Fixture().use{f->
            f.store.saveCharacter(f.copy.id,null,"林栀","虚构同学")
            f.send("记忆关闭")
            assertEquals(1,f.requests.size)
            assertTrue(f.extractRequests().isEmpty())
            assertFalse(f.requests.single().fixtureSystem().contains(FULL_CURRENT_STATE_RULE))
        }
    }

    @Test fun pureStateInquiryAlwaysGeneratesThenUsesConfirmedActualSnapshot()=runBlocking{
        Fixture().use{f->
            f.initialize(StateSchema.characterDefaults())
            f.stageOne=f.complete(null,change(path="/穿着",value="蓝外套"))
            f.stageTwo="我穿着蓝外套。"
            val input=CreativeInput(true,"","你穿什么？")
            f.repo.ask(input.message(),null,input).collect{}
            assertEquals(2,f.requests.size)
            assertTrue("本轮状态查询" in f.requests.last().fixtureSystem())
            assertTrue("蓝外套" in f.requests.last().fixtureSystem())
            assertFalse("stateChanges" in f.requests.last().fixtureSystem())
            val thread=f.store.threads(f.copy.id).single().id
            assertEquals("蓝外套",f.state(thread).getString("穿着"))
        }
    }

    @Test fun newStateDecoderValidatesOnlyDynamicBusinessFieldsAndIgnoresOldEvidenceText(){
        val owner=StateOwner("fiction","林栀",StateScope.Role,StateSnapshot())
        val baseline=StateBaseline(schema,listOf(owner))
        val valid=inspectCurrentStateChanges(extraction(change().put("evidence","不存在的引文也不再作为状态协议")),baseline)
        assertEquals(1,valid.plan!!.changes.size)
        assertEquals("2",valid.plan!!.changes.single().value.toString())
        assertNotNull(inspectCurrentStateChanges(extraction(change().put("evidence",JSONObject.NULL)),baseline).plan)
        assertEquals(0,inspectCurrentStateChanges("[]",baseline).plan!!.changes.size)
        val schemaJson=JSONObject(currentStateSchema(baseline))
        assertFalse(schemaJson.toString().contains("evidence"))
        assertFalse(schemaJson.toString().contains("statePlan"))
        val failures=listOf(
            extraction(change(target="不存在")) to StatePlanIssue.Target,
            extraction(change(path="/不存在")) to StatePlanIssue.Path,
            extraction(change(path="/体况",value="错误")) to StatePlanIssue.Locked,
            extraction(change(),change()) to StatePlanIssue.Duplicate,
            extraction(change(value="坏值")) to StatePlanIssue.Type,
            extraction(change().put("op","replace")) to StatePlanIssue.Operation)
        for((raw,issue)in failures)assertEquals(issue,inspectCurrentStateChanges(raw,baseline).issue)
    }

    @Test fun completedHistoryContextRespectsCopyChapterAndRecallCutoffs()=runBlocking{
        for(recall in listOf(false,true)) Fixture().use{f->
            f.store.saveCharacter(f.copy.id,null,"林栀","虚构角色")
            f.stageTwo="早章原文标记。";f.send("早章")
            f.stageTwo="中章原文标记。";val current=f.send("中章")
            f.stageTwo="未来章原文标记。";f.send("未来章")
            val other=f.store.createChapterCopy("其他副本",false)
            f.store.saveCharacter(other,null,"林栀","其他副本角色")
            val outside=CreativeRepository(f.store,f.model,CreativeCopy(other,"其他副本",false))
            f.stageTwo="其他副本秘密标记。";outside.ask("其他副本",null,null).collect{}
            f.store.select(f.copy.id)
            f.store.updateCopy(f.copy.id,f.copy.name,recall)
            f.store.setStateEnabled(f.copy.id,true)
            val selected=CreativeRepository(f.store,f.model,f.copy.copy(recall=recall))
            f.stageOne=fixtureCompleteExtractionText(selected.stateBaseline(current));f.stageTwo="中章继续。"
            selected.ask("中章新输入",current,null).collect{}
            val raw=f.payload().toString()
            assertTrue(raw.contains("中章原文标记"))
            assertEquals(recall,raw.contains("早章原文标记"))
            assertFalse(raw.contains("未来章原文标记")||raw.contains("其他副本秘密标记"))
            assertFalse("中章新输入" in f.payload().getJSONArray("completedTurns").toString())
            assertEquals("中章新输入",f.payload().getJSONObject("currentTurn").getString("text"))
        }
    }

    @Test fun captureGeneratedWiresForRealModel()=runBlocking{
        for(old in listOf(true,false))Fixture().use{f->
            f.store.saveCharacter(f.copy.id,null,"林栀","虚构同学，喜欢读书，平时穿浅蓝校服。")
            var thread:String?=null
            if(old){
                f.stageTwo="林栀穿着蓝色外套，在图书馆读书。";thread=f.send("旧轮一")
                f.stageTwo="林栀换上白色针织衫。她吃完苹果，开始整理书包。";f.send("旧轮二",thread)
            }
            f.store.setStateEnabled(f.copy.id,true)
            val before=f.repo.stateBaseline(thread)
            // These are explicit synthetic, complete snapshots used only to capture actual wire.
            f.stageOne=f.complete(thread,change(path="/穿着",value=if(old)"白色针织衫" else "浅蓝校服"),
                change(path="/位置",value="图书馆"),change(path="/身体状况",value="健康"),
                change(path="/情绪",value="平静"),change(path="/动作",value=if(old)"整理书包" else "读书"))
            f.stageTwo="林栀微笑着看向我。"
            val first=CreativeInput(true,"",if(old)"我们继续散步吧。" else "你好，今天过得怎么样？")
            f.repo.ask(first.message(),thread,first).collect{}
            val firstThread=thread?:f.store.threads(f.copy.id).single().id
            val after=f.state(firstThread)
            val firstRequestCount=f.requests.size
            f.stageOne=f.complete(firstThread)
            f.stageTwo="林栀继续读书。"
            val next=CreativeInput(true,"","那我们继续聊聊吧。")
            f.repo.ask(next.message(),firstThread,next).collect{}
            val proof=JSONObject().put("requests",JSONArray(f.requests)).put("nativeSchema",JSONObject(currentStateSchema(before,fullSnapshot=true)))
                .put("before",JSONObject(before.owners.single().snapshot.json)).put("after",after)
                .put("firstRequestCount",firstRequestCount)
                .put("history",JSONArray(f.repo.history(firstThread).map{JSONObject().put("role",it.role).put("text",it.text)}))
            File(base.cacheDir,if(old)"full-state-old-app-proof.json" else "full-state-fresh-app-proof.json")
                .writeText(proof.toString())
        }
    }

    @Test fun legacyLocalQwenStateResponsesMustNowCoverAllFields()=runBlocking{
        org.junit.Assume.assumeTrue("Requires four untouched fictional local Qwen captures",
            InstrumentationRegistry.getArguments().getString("generatedQwenReplay")=="1")
        fun capture(case:String,stage:String,kind:String)=JSONObject(File(base.cacheDir,
            "generated-qwen-$case-$stage-$kind.json").readText(Charsets.UTF_8))
        fun canonical(value:Any?):Any?=when(value){
            is JSONObject->value.keys().asSequence().sorted().associateWith{canonical(value.get(it))}
            is JSONArray->(0 until value.length()).map{canonical(value.get(it))}
            else->value
        }
        for(case in listOf("old","fresh","continuous","initial-explicit"))Fixture().use{f->
            val profile=if(case=="initial-explicit")"虚构同学，喜欢读书。故事开始时林栀在图书馆靠窗座位，穿浅蓝校服，随身带一本诗集。"
                else "虚构同学，喜欢读书，平时穿浅蓝校服。"
            f.store.saveCharacter(f.copy.id,null,"林栀",profile)
            var thread:String?=null
            if(case=="old"){
                f.stageTwo="林栀穿着蓝色外套，在图书馆读书。";thread=f.send("旧轮一")
                f.stageTwo="林栀换上白色针织衫。她吃完苹果，开始整理书包。";f.send("旧轮二",thread)
            }
            f.store.setStateEnabled(f.copy.id,true)
            if(case=="continuous"){
                f.stageOne=f.complete(null,change(path="/穿着",value="浅蓝校服"))
                f.stageTwo="林栀微笑着看向我。"
                val initial=CreativeInput(true,"","你好，今天过得怎么样？")
                f.repo.ask(initial.message(),null,initial).collect{}
                thread=f.store.threads(f.copy.id).single().id
            }
            val before=f.repo.stateBaseline(thread)
            val stateRequest=capture(case,"state","request")
            assertEquals(canonical(JSONObject(currentStateSchema(before))),canonical(stateRequest.getJSONObject("format")))
            val stateResponse=capture(case,"state","response")
            f.stageOne=stateResponse.getJSONObject("message").getString("content")
            f.stageOneReason=stateResponse.getString("done_reason")
            val changes=inspectCurrentStateChanges(f.stageOne,before).plan?.changes
            assertNotNull("Actual local model state shape",changes)
            assertEquals("stop",f.stageOneReason)
            val inspected=inspectFullCurrentStateChanges(f.stageOne,before)
            if(case!="old"){
                assertEquals(StatePlanIssue.Missing,inspected.issue)
                val draft="旧模型稀疏状态回放"
                f.repo.saveEditor(LocalAiEditor(thread,draft,CreativeInput()))
                val priorRequests=f.requests.size
                val error=runCatching{f.repo.ask(draft,thread,null).collect{}}.exceptionOrNull()
                assertTrue((error as? ApiError)?.message.orEmpty().contains("缺少必填状态字段"))
                assertEquals(priorRequests+2,f.requests.size)
                assertEquals(before,f.repo.stateBaseline(thread))
                assertEquals(draft,f.repo.editor().draft)
                return@use
            }
            assertNotNull(inspected.plan)
            val expected=prepareCurrentStateCommit(before,requireNotNull(changes),fullSnapshot=true)
            assertNull(expected.problem)
            val expectedState=JSONObject(expected.writes.singleOrNull()?.next ?: before.owners.single().snapshot.json)
            val proseResponse=capture(case,"prose","response")
            f.stageTwo=proseResponse.getJSONObject("message").getString("content")
            f.stageTwoReason=proseResponse.getString("done_reason")
            val oldCount=thread?.let{f.repo.history(it).size}?:0
            f.onProse={runBlocking{
                assertEquals(canonical(expectedState),canonical(f.state(thread)))
                assertEquals(oldCount,thread?.let{f.repo.history(it).size}?:0)
            };Unit}
            val input=CreativeInput(true,"",when(case){
                "old"->"我们继续散步吧。"
                "fresh","initial-explicit"->"你好，今天过得怎么样？"
                else->"那我们继续聊聊吧。"
            })
            f.repo.ask(input.message(),thread,input).collect{}
            // The archived local inference used the old prompt; payload and raw response
            // remain real, but we do not claim its system instruction is the new one.
            assertEquals(canonical(stateRequest.getJSONArray("messages").getJSONObject(1)),
                canonical(f.extractRequests().last().getJSONArray("messages").getJSONObject(1)))
            assertTrue(FULL_CURRENT_STATE_RULE in f.extractRequests().last().fixtureSystem())
            assertEquals(canonical(capture(case,"prose","request").getJSONArray("messages")),canonical(f.requests.last().getJSONArray("messages")))
            assertFalse(f.requests.last().has("response_format"))
            val id=thread?:f.store.threads(f.copy.id).single().id
            val saved=f.repo.history(id).last()
            assertTrue(saved.complete)
            assertEquals(canonical(expectedState),canonical(f.state(id)))
            val narrative=QuickNarrativeOutput(legacy=true).let{it.accept(f.stageTwo)+it.finish()}
            assertEquals(narrative.filterNot(Char::isWhitespace),saved.text.filterNot(Char::isWhitespace))
            val proof=JSONObject().put("requests",JSONArray(f.requests)).put("state",f.state(id))
                .put("body",saved.text).put("complete",saved.complete)
            File(base.cacheDir,"generated-qwen-$case-replay-proof.json").writeText(proof.toString())
        }
    }

    /** Original current-model responses are never supplemented by the fixture. */
    @Test fun concreteQwenBlankAndJsonModeReplay()=runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("fullStateQwenReplay")=="1")
        for (case in listOf("blank","online")) Fixture().use { f ->
            fun capture(kind:String) = JSONObject(File(base.cacheDir,"full-qwen-$case-state-$kind.json").readText())
            if (case=="blank") f.store.saveCharacter(f.copy.id,null,"林栀","")
            else for (name in listOf("测试甲","测试乙","测试丙","测试丁"))
                f.store.saveCharacter(f.copy.id,null,name,"虚构中性测试角色，仅验证状态包结构。")
            f.store.setStateEnabled(f.copy.id,true)
            f.stageOne=capture("response").getJSONObject("message").getString("content")
            f.stageOneReason=capture("response").getString("done_reason")
            f.onProse={
                val frame=runBlocking { f.repo.stateBaseline(null) }
                assertEquals(if (case=="blank") 1 else 4, frame.owners.size)
                for (owner in frame.owners) {
                    val json=JSONObject(owner.snapshot.json)
                    assertEquals(5,json.length())
                    for (key in json.keys()) assertTrue(concreteStateValue(json.get(key)))
                }
            }
            f.send("hi")
            assertEquals(2,f.requests.size)
            val expected=capture("request").getJSONArray("messages")
            val actual=f.requests.first().getJSONArray("messages")
            for (i in 0 until expected.length())
                assertEquals(expected.getJSONObject(i).getString("content"),actual.getJSONObject(i).getString("content"))
        }
    }

    @Test fun actualLocalFullStateWireReplay()=runBlocking {
        org.junit.Assume.assumeTrue("Requires current real local Qwen captures",
            InstrumentationRegistry.getArguments().getString("fullStateQwenReplay")=="1")
        fun capture(case:String,stage:String,kind:String)=JSONObject(File(base.cacheDir,
            "full-qwen-$case-$stage-$kind.json").readText(Charsets.UTF_8))
        fun canonical(value:Any?):Any?=when(value){
            is JSONObject->value.keys().asSequence().sorted().associateWith{canonical(value.get(it))}
            is JSONArray->(0 until value.length()).map{canonical(value.get(it))}
            else->value
        }
        fun byTarget(frame:StateBaseline)=JSONObject().also{out->
            frame.owners.forEach{out.put(it.target,JSONObject(it.snapshot.json))}
        }
        for(case in listOf("four","old","fresh","continuous")) Fixture().use { f ->
            var thread:String?=null
            if(case=="four"){
                for(name in listOf("测试甲","测试乙","测试丙","测试丁"))
                    f.store.saveCharacter(f.copy.id,null,name,"虚构中性测试角色，仅验证状态包结构。")
            } else f.store.saveCharacter(f.copy.id,null,"林栀","虚构同学，喜欢读书，平时穿浅蓝校服。")
            if(case=="old"){
                f.stageTwo="林栀穿着蓝色外套，在图书馆读书。";thread=f.send("旧轮一")
                f.stageTwo="林栀换上白色针织衫。她吃完苹果，开始整理书包。";f.send("旧轮二",thread)
            }
            f.store.setStateEnabled(f.copy.id,true)
            if(case=="continuous"){
                // The app proof used this explicit completed scaffold, not a prior real Qwen generation.
                f.stageOne=f.complete(null,change(path="/穿着",value="浅蓝校服"),
                    change(path="/位置",value="图书馆"),change(path="/身体状况",value="健康"),
                    change(path="/情绪",value="平静"),change(path="/动作",value="读书"))
                f.stageTwo="林栀微笑着看向我。"
                val initial=CreativeInput(true,"","你好，今天过得怎么样？")
                f.repo.ask(initial.message(),null,initial).collect{}
                thread=f.store.threads(f.copy.id).single().id
            }
            val before=f.repo.stateBaseline(thread)
            val oldCount=thread?.let{f.repo.history(it).size}?:0
            val firstIndex=f.requests.size
            val stateRequest=capture(case,"state","request")
            val native=JSONObject(currentStateSchema(before,fullSnapshot=true))
            assertEquals(canonical(native),canonical(stateRequest.getJSONObject("format")))
            val stateResponse=capture(case,"state","response")
            f.stageOne=stateResponse.getJSONObject("message").getString("content")
            f.stageOneReason=stateResponse.getString("done_reason")
            val inspection=inspectFullCurrentStateChanges(f.stageOne,before)
            val commit=inspection.plan?.let{prepareCurrentStateCommit(before,it.changes,fullSnapshot=true)}
            val valid=f.stageOneReason=="stop" && commit!=null && commit.problem==null
            val expected=byTarget(before)
            commit?.writes?.forEach{expected.put(it.owner.target,JSONObject(it.next))}
            val input=CreativeInput(true,"",when(case){
                "four"->"hi"
                "old"->"我们继续散步吧。"
                "fresh"->"你好，今天过得怎么样？"
                else->"那我们继续聊聊吧。"
            })
            val draft=input.dialogue
            f.repo.saveEditor(LocalAiEditor(thread,"",input))
            val proof=JSONObject().put("case",case).put("before",byTarget(before)).put("raw",f.stageOne)
                .put("nativeSchema",native).put("reason",f.stageOneReason).put("stateAccepted",valid)
            if(valid){
                val modelProse=capture(case,"prose","response")
                f.stageTwo=modelProse.getJSONObject("message").getString("content")
                f.stageTwoReason=modelProse.getString("done_reason")
                f.onProse={runBlocking{
                    assertEquals(canonical(expected),canonical(byTarget(f.repo.stateBaseline(thread))))
                    assertEquals(oldCount,thread?.let{f.repo.history(it).size}?:0)
                };Unit}
            }
            var diag:StateJsonDiagnostic?=null
            val outcome=runCatching{f.repo.ask(input.message(),thread,input,
                onStateDiagnostic={diag=it}).collect{}}
            val actualRequests=f.requests.drop(firstIndex)
            assertEquals(canonical(stateRequest.getJSONArray("messages")),
                canonical(actualRequests.first().getJSONArray("messages")))
            proof.put("requests",JSONArray(actualRequests)).put("diagnosticRaw",diag?.raw ?: JSONObject.NULL)
            if(!valid){
                val error=outcome.exceptionOrNull()
                assertTrue(error is ApiError)
                assertEquals(1,actualRequests.size)
                assertEquals(before,f.repo.stateBaseline(thread))
                assertEquals(oldCount,thread?.let{f.repo.history(it).size}?:0)
                assertEquals(draft,f.repo.editor().creativeInput.dialogue)
                proof.put("error",(error as ApiError).message).put("after",byTarget(before))
            } else {
                assertEquals(2,actualRequests.size)
                val proseRequest=capture(case,"prose","request")
                assertEquals(canonical(proseRequest.getJSONArray("messages")),
                    canonical(actualRequests.last().getJSONArray("messages")))
                assertFalse(actualRequests.last().has("response_format"))
                val id=thread?:f.store.threads(f.copy.id).singleOrNull()?.id
                val saved=id?.let {f.repo.history(it).lastOrNull()}
                val complete=outcome.isSuccess && saved?.role=="assistant" && saved?.complete==true
                val actual=byTarget(f.repo.stateBaseline(id))
                if(complete){
                    assertEquals(canonical(expected),canonical(actual))
                    val narrative=QuickNarrativeOutput(legacy=true).let{it.accept(f.stageTwo)+it.finish()}
                    assertEquals(narrative.filterNot(Char::isWhitespace),requireNotNull(saved).text.filterNot(Char::isWhitespace))
                } else assertEquals(canonical(byTarget(before)),canonical(actual))
                proof.put("beforeProse",expected).put("after",actual).put("complete",complete)
                    .put("body",saved?.text ?: JSONObject.NULL)
            }
            File(base.cacheDir,"full-qwen-$case-replay-proof.json").writeText(proof.toString())
            if(case=="fresh" && proof.optBoolean("complete")){
                val id=f.store.threads(f.copy.id).single().id
                val chainBefore=f.repo.stateBaseline(id)
                val chainRows=f.store.writableDatabase.queryList("SELECT COUNT(*) FROM creative_story_state"){getInt(0)}.single()
                val chainIndex=f.requests.size
                val priorBody=f.repo.history(id).last().text // truly generated in the preceding replay
                val next=CreativeInput(true,"","那我们继续聊聊吧。")
                f.onProse={}
                val chainSchema=JSONObject(currentStateSchema(chainBefore,fullSnapshot=true))
                if(InstrumentationRegistry.getArguments().getString("fullStateQwenChain")!="1"){
                    // Capture only: an explicit unchanged synthetic response gives the
                    // verifier the exact next actual app request after REAL prior prose.
                    f.stageOne=f.complete(id)
                    f.stageOneReason="stop";f.stageTwoReason="stop";f.stageTwo="虚构捕获模板。"
                    f.repo.ask(next.message(),id,next).collect{}
                    val chainProof=JSONObject().put("requests",JSONArray(f.requests.drop(chainIndex)))
                        .put("nativeSchema",chainSchema).put("before",JSONObject(chainBefore.owners.single().snapshot.json))
                        .put("after",f.state(id)).put("priorModelBody",priorBody)
                    File(base.cacheDir,"full-state-chain-app-proof.json").writeText(chainProof.toString())
                } else {
                    val request=capture("chain","state","request")
                    val response=capture("chain","state","response")
                    assertEquals(canonical(chainSchema),canonical(request.getJSONObject("format")))
                    f.stageOne=response.getJSONObject("message").getString("content")
                    f.stageOneReason=response.getString("done_reason")
                    val parsed=inspectFullCurrentStateChanges(f.stageOne,chainBefore)
                    val result=parsed.plan?.let{prepareCurrentStateCommit(chainBefore,it.changes,fullSnapshot=true)}
                    val chainValid=f.stageOneReason=="stop" && result!=null && result.problem==null
                    val expectedState=JSONObject(result?.writes?.singleOrNull()?.next ?: chainBefore.owners.single().snapshot.json)
                    if(chainValid){
                        val body=capture("chain","prose","response")
                        f.stageTwo=body.getJSONObject("message").getString("content")
                        f.stageTwoReason=body.getString("done_reason")
                        f.onProse={runBlocking{assertEquals(canonical(expectedState),canonical(f.state(id)))};Unit}
                    }
                    f.repo.saveEditor(LocalAiEditor(id,"",next))
                    var chainDiag:StateJsonDiagnostic?=null
                    val answer=runCatching{f.repo.ask(next.message(),id,next,
                        onStateDiagnostic={chainDiag=it}).collect{}}
                    val wires=f.requests.drop(chainIndex)
                    assertEquals(canonical(request.getJSONArray("messages")),canonical(wires[0].getJSONArray("messages")))
                    val sent=JSONObject(wires[0].getJSONArray("messages").getJSONObject(1).getString("content"))
                    assertEquals(priorBody,sent.getJSONArray("completedTurns").getJSONObject(0).getString("assistantReply"))
                    val chainProof=JSONObject().put("requests",JSONArray(wires)).put("stateAccepted",chainValid)
                        .put("priorModelBody",priorBody).put("raw",f.stageOne).put("diagnosticRaw",chainDiag?.raw ?: JSONObject.NULL)
                        .put("before",JSONObject(chainBefore.owners.single().snapshot.json)).put("after",f.state(id))
                    if(chainValid){
                        assertEquals(2,wires.size)
                        assertEquals(canonical(capture("chain","prose","request").getJSONArray("messages")),
                            canonical(wires[1].getJSONArray("messages")))
                        val last=f.repo.history(id).last()
                        assertTrue(answer.isSuccess)
                        assertTrue(last.complete)
                        assertEquals(canonical(expectedState),canonical(f.state(id)))
                        if(result!!.writes.isEmpty()){
                            assertEquals(chainRows,f.store.writableDatabase.queryList("SELECT COUNT(*) FROM creative_story_state"){getInt(0)}.single())
                            assertEquals(chainBefore,f.repo.stateBaseline(id))
                        }
                        chainProof.put("complete",true).put("body",last.text).put("changedOwners",result.writes.size)
                    } else {
                        assertTrue(answer.exceptionOrNull() is ApiError)
                        assertEquals(1,wires.size)
                        assertEquals(chainBefore,f.repo.stateBaseline(id))
                        assertEquals(next.dialogue,f.repo.editor().creativeInput.dialogue)
                        chainProof.put("error",answer.exceptionOrNull()?.message)
                    }
                    File(base.cacheDir,"full-qwen-chain-replay-proof.json").writeText(chainProof.toString())
                }
            }
        }
    }

    private suspend fun actionSceneScaffold(f:Fixture):String {
        f.store.saveCharacter(f.copy.id,null,"测试甲","虚构同学，在教室中读书，穿白衬衣。")
        f.store.saveCharacter(f.copy.id,null,"测试乙","虚构同学，在教室中写字，穿灰外套。")
        f.store.setStateEnabled(f.copy.id,true)
        val ops=listOf("测试甲","测试乙").flatMapIndexed { i,name->
            val target="角色:"+name
            listOf(change(target,"/位置","教室"),
                change(target,"/穿着",if(i==0)"白衬衣" else "灰外套"),
                change(target,"/身体状况","健康"),
                change(target,"/情绪",if(i==0)"紧张" else "平静"),
                change(target,"/动作",if(i==0)"读书" else "写字"))
        }
        f.stageOne=extraction(*ops.toTypedArray())
        // Deliberate, completed story: one role changes activity and mood; all else remains.
        f.stageTwo="测试甲原本紧张地读书。测试甲合上课本，仍把课本带在身边，走到教室的黑板前开始擦黑板。测试甲现在正在擦黑板，神情轻松，仍穿白衬衣，身体健康。测试乙始终坐在原位平静地写字，穿原来的灰外套，身体健康，手边仍有铅笔。"
        return f.send("在教室。")
    }

    @Test fun captureActionChangeWire()=runBlocking{
        Fixture().use{f->
            val thread=actionSceneScaffold(f)
            val before=f.repo.stateBaseline(thread)
            val priorCount=f.requests.size
            val next=CreativeInput(true,"","继续吧。")
            f.stageOne=f.complete(thread,change("角色:测试甲","/动作","擦黑板"),change("角色:测试甲","/情绪","轻松"))
            f.stageTwo="测试甲擦着黑板，测试乙继续写字。"
            f.repo.ask(next.message(),thread,next).collect{}
            val proof=JSONObject().put("requests",JSONArray(f.requests.drop(priorCount)))
                .put("nativeSchema",JSONObject(currentStateSchema(before,fullSnapshot=true)))
                .put("beforeStates",JSONObject(before.owners.associate{it.target to JSONObject(it.snapshot.json)}))
                .put("afterStates",JSONObject(f.repo.stateBaseline(thread).owners.associate{it.target to JSONObject(it.snapshot.json)}))
            File(base.cacheDir,"full-state-action-app-proof.json").writeText(proof.toString())
        }
    }

    /** This reports real model semantic behavior honestly, even if a complete packet is stale. */
    @Test fun actualLocalFullActionChangeWireReplay()=runBlocking {
        org.junit.Assume.assumeTrue("Requires the real action-change capture",
            InstrumentationRegistry.getArguments().getString("fullStateQwenChain")=="1")
        fun capture(stage:String,kind:String)=JSONObject(File(base.cacheDir,
            "full-qwen-action-$stage-$kind.json").readText(Charsets.UTF_8))
        fun canonical(value:Any?):Any?=when(value){
            is JSONObject->value.keys().asSequence().sorted().associateWith{canonical(value.get(it))}
            is JSONArray->(0 until value.length()).map{canonical(value.get(it))}
            else->value
        }
        fun states(frame:StateBaseline)=JSONObject(frame.owners.associate{it.target to JSONObject(it.snapshot.json)})
        Fixture().use{f->
            val thread=actionSceneScaffold(f)
            val before=f.repo.stateBaseline(thread)
            val initialRequests=f.requests.size
            val stateRequest=capture("state","request")
            val stateResponse=capture("state","response")
            val schemaJson=JSONObject(currentStateSchema(before,fullSnapshot=true))
            assertEquals(canonical(schemaJson),canonical(stateRequest.getJSONObject("format")))
            f.stageOne=stateResponse.getJSONObject("message").getString("content")
            f.stageOneReason=stateResponse.getString("done_reason")
            val inspected=inspectFullCurrentStateChanges(f.stageOne,before)
            val commit=inspected.plan?.let{prepareCurrentStateCommit(before,it.changes,fullSnapshot=true)}
            val valid=f.stageOneReason=="stop" && commit!=null && commit.problem==null
            val expected=states(before)
            commit?.writes?.forEach{expected.put(it.owner.target,JSONObject(it.next))}
            if(valid){
                val body=capture("prose","response")
                f.stageTwo=body.getJSONObject("message").getString("content")
                f.stageTwoReason=body.getString("done_reason")
                f.onProse={runBlocking{assertEquals(canonical(expected),canonical(states(f.repo.stateBaseline(thread))))};Unit}
            }
            val next=CreativeInput(true,"","继续吧。")
            f.repo.saveEditor(LocalAiEditor(thread,"",next))
            var diag:StateJsonDiagnostic?=null
            val outcome=runCatching{f.repo.ask(next.message(),thread,next,onStateDiagnostic={diag=it}).collect{}}
            val wires=f.requests.drop(initialRequests)
            assertEquals(canonical(stateRequest.getJSONArray("messages")),canonical(wires[0].getJSONArray("messages")))
            val after=states(f.repo.stateBaseline(thread))
            val original=states(before)
            val proof=JSONObject().put("requests",JSONArray(wires)).put("raw",f.stageOne)
                .put("diagnosticRaw",diag?.raw ?: JSONObject.NULL).put("stateAccepted",valid)
                .put("before",original).put("after",after)
            if(valid){
                assertEquals(2,wires.size)
                assertEquals(canonical(capture("prose","request").getJSONArray("messages")),canonical(wires[1].getJSONArray("messages")))
                assertTrue(outcome.isSuccess)
                val last=f.repo.history(thread).last()
                assertTrue(last.complete)
                assertEquals(canonical(expected),canonical(after))
                val actorA=after.getJSONObject("角色:测试甲")
                val actorB=after.getJSONObject("角色:测试乙")
                proof.put("complete",true).put("body",last.text)
                    .put("actionMatches","擦黑板" in actorA.optString("动作"))
                    .put("moodMatches","轻松" in actorA.optString("情绪"))
                    .put("clothingUnchanged",actorA.optString("穿着")==original.getJSONObject("角色:测试甲").optString("穿着"))
                    .put("otherUnchanged",canonical(actorB)==canonical(original.getJSONObject("角色:测试乙")))
            }else{
                assertTrue(outcome.exceptionOrNull() is ApiError)
                assertEquals(1,wires.size);assertEquals(before,f.repo.stateBaseline(thread))
                assertEquals(next.dialogue,f.repo.editor().creativeInput.dialogue)
                proof.put("error",outcome.exceptionOrNull()?.message)
            }
            File(base.cacheDir,"full-qwen-action-replay-proof.json").writeText(proof.toString())
        }
    }

    @Test fun migration32PreservesOldRowsAndAddsOnlyAttemptAnchor(){
        Fixture().use{f->
            android.database.sqlite.SQLiteDatabase.create(null).use{db->
                db.setForeignKeyConstraintsEnabled(true)
                db.execSQL("CREATE TABLE copies(id TEXT PRIMARY KEY)")
                db.execSQL("CREATE TABLE threads(id TEXT PRIMARY KEY,copy_id TEXT REFERENCES copies(id),story_order INTEGER)")
                db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY,thread_id TEXT REFERENCES threads(id),role TEXT,body TEXT,complete INTEGER)")
                CreativeStoryState.create(db)
                db.execSQL("ALTER TABLE creative_story_state ADD COLUMN pending INTEGER NOT NULL DEFAULT 0")
                db.execSQL("INSERT INTO copies VALUES('copy')")
                db.execSQL("INSERT INTO threads VALUES('chapter','copy',1)")
                db.execSQL("INSERT INTO messages VALUES(1,'chapter','user','原始输入',1),(2,'chapter','assistant','原始正文',1)")
                db.execSQL("INSERT INTO creative_story_state(copy_id,thread_id,reply_id,owner_id,changes) VALUES(?,?,?,?,?)",
                    arrayOf<Any>("copy","chapter",2,"role","{\"count\":2}"))
                HistoryState.create(db)
                f.store.onUpgrade(db,32,33)
                assertEquals(listOf("原始输入","原始正文"),db.queryList("SELECT body FROM messages ORDER BY id"){getString(0)})
                assertEquals("{\"count\":2}",db.queryList("SELECT changes FROM creative_story_state"){getString(0)}.single())
                assertEquals(0,db.queryList("SELECT COUNT(*) FROM creative_generated_state_attempts"){getInt(0)}.single())
                assertTrue(db.queryList("SELECT snapshot_attempt FROM creative_story_state"){isNull(0)}.single())
            }
        }
    }
}
