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
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

/** Actual app outbox; no user DB, real API key, network or phone. */
class PlanningJsonModeTest {
    private val base get()=InstrumentationRegistry.getInstrumentation().targetContext

    private inner class Fixture(val official:Boolean):AutoCloseable {
        val nonce=UUID.randomUUID().toString()
        val dir=File(base.cacheDir,"plan-json-mode-"+nonce).also{check(it.mkdir())}
        val ctx=object:ContextWrapper(base) {
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext():Context=this
            override fun getSharedPreferences(n:String,m:Int)=base.getSharedPreferences("plan-json-mode-"+nonce+n,m)
        }
        val store=CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply{isAccessible=true}.newInstance(ctx)
        val copy=runBlocking{store.copies().first()}
        val requests=mutableListOf<JSONObject>()
        val address=if(official)"https://api.deepseek.com" else "https://synthetic.invalid"
        var reject:Int?=null
        var code="unsupported_response_format"
        var stageOne="""{"stateChanges":[]}"""
        val api=ApiChat { endpoint->
            assertEquals(address+"/chat/completions",endpoint.toString())
            object:HttpsURLConnection(URL(address)){
                private val sink=ByteArrayOutputStream()
                private lateinit var request:JSONObject
                override fun getOutputStream()=sink
                override fun getResponseCode():Int {
                    request=JSONObject(sink.toString("UTF-8"))
                    requests+=request
                    return reject?:200
                }
                override fun getErrorStream():InputStream=JSONObject().put("error",JSONObject().put("code",code))
                    .toString().byteInputStream()
                override fun getInputStream():InputStream=if(request.fixtureIsExtraction())request.fixtureReply(stageOne)
                    else request.fixtureReply("林栀点点头。")
                override fun connect()=Unit
                override fun disconnect()=Unit
                override fun usingProxy()=false
                override fun getCipherSuite()="fixture"
                override fun getLocalCertificates():Array<Certificate>?=null
                override fun getServerCertificates()=emptyArray<Certificate>()
            }
        }
        val model=LocalModelClient(ctx,AiProfile(address=address,model="fixture",hasKey=true,enabled=true),api){_,_->"fixture"}
        val repo=CreativeRepository(store,model,copy)
        suspend fun role() { store.saveCharacter(copy.id,null,"林栀","虚构的安静学生") }
        suspend fun turn(thread:String?,input:String,body:String):String {
            val start=store.startReply(copy.id,thread,input,false,emptyList(),null,false)
            store.finishReply(copy.id,start,body,true,emptySet(),null,false)
            return start.threadId
        }
        override fun close()=store.close()
    }

    private fun assertExtractionWire(request:JSONObject) {
        assertTrue(request.fixtureIsExtraction())
        assertFalse(request.getBoolean("stream"))
        assertEquals("json_object",request.getJSONObject("response_format").getString("type"))
        assertEquals(1,request.getJSONObject("response_format").length())
        assertEquals(1,request.fixtureSystem().lineSequence().count{it==APPROVED_HISTORY_EXTRACTION})
        assertEquals(1,request.fixtureSystem().lineSequence().count{it==APPROVED_HISTORY_CONTRACT})
        assertTrue(request.fixtureSystem().contains("角色:林栀 "))
        request.fixtureAssertExtractionRequest()
        assertEquals("虚构的安静学生",request.fixtureGenerationData().getJSONArray("roles").getJSONObject(0).getString("profile"))
        assertFalse(RETIRED_PLANNED_NARRATIVE in request.fixtureSystem())
    }

    @Test fun firstActivationMidStoryUsesJsonModeAndPreservesAllOriginalHistory()=runBlocking {
        Fixture(true).use { f->
            f.role()
            assertFalse(f.store.stateEnabled(f.copy.id))
            val u1="放学去图书馆。";val a1="林栀在图书馆等我，她穿着蓝外套。"
            val u2="一起读书吧。";val a2="林栀翻开书，阳光照进窗户。"
            val thread=f.turn(null,u1,a1)
            f.turn(thread,u2,a2)
            f.store.setStateEnabled(f.copy.id,true)
            assertNull(f.store.memoryBoundary(f.copy.id))
            assertEquals("{}",f.repo.stateBaseline(thread).owners.single().snapshot.json)
            val input=CreativeInput(true,"","好久不见，一起出去走走吧。")
            f.stageOne=fixtureCompleteExtractionText(f.repo.stateBaseline(thread))
            f.repo.ask(input.message(),thread,input).collect{}
            assertEquals(2,f.requests.size)
            val plan=f.requests[0];assertExtractionWire(plan)
            assertTrue("角色:林栀 {}" in plan.fixtureSystem())
            val messages=plan.getJSONArray("messages")
            assertEquals(2,messages.length())
            val turns=plan.fixtureCompletedTurns()
            assertEquals(2,turns.length())
            assertEquals(listOf(a1,a2),(0 until turns.length()).map{turns.getJSONObject(it).getString("assistantReply")})
            assertEquals(listOf(u1,u2),(0 until turns.length()).map{turns.getJSONObject(it).getString("userScene")})
            assertFalse(input.dialogue in turns.toString())
            assertEquals(input.dialogue, plan.fixtureGenerationData().getJSONObject("currentTurn").getString("userSpeech"))
            assertEquals("disabled",plan.getJSONObject("thinking").getString("type"))
            val final=f.requests[1]
            assertFalse(final.has("response_format"))
            assertTrue(final.getBoolean("stream"))
            assertFalse(RETIRED_PLANNED_NARRATIVE in final.fixtureSystem() || "stateChanges" in final.fixtureSystem())
            assertEquals("disabled",final.getJSONObject("thinking").getString("type"))
            assertEquals("林栀点点头。",f.repo.history(thread).last().text)
        }
    }

    @Test fun firstDialogueInFreshEmptyPoolUsesJsonModeOnlyForPlanning()=runBlocking {
        Fixture(false).use { f->
            f.role();f.store.setStateEnabled(f.copy.id,true)
            val input=CreativeInput(true,"","你好。")
            f.stageOne=fixtureCompleteExtractionText(f.repo.stateBaseline(null),JSONArray().put(JSONObject()
                .put("target","角色:林栀").put("path","/穿着").put("op","set").put("value","蓝色外套")))
            f.repo.ask(input.message(),null,input).collect{}
            assertEquals(2,f.requests.size)
            assertExtractionWire(f.requests[0])
            assertEquals(0,f.requests[0].fixtureCompletedTurns().length())
            assertEquals(input.dialogue, f.requests[0].fixtureGenerationData().getJSONObject("currentTurn").getString("userSpeech"))
            assertFalse(f.requests[1].has("response_format"))
            assertTrue("蓝色外套" in f.requests[1].fixtureSystem())
            val thread=f.store.threads(f.copy.id).single().id
            assertEquals("蓝色外套",JSONObject(f.repo.stateBaseline(thread).owners.single().snapshot.json).getString("穿着"))
            val next=CreativeInput(true,"","接着聊吧。")
            f.stageOne=fixtureCompleteExtractionText(f.repo.stateBaseline(thread))
            f.repo.ask(next.message(),thread,next).collect{}
            assertEquals(4,f.requests.size)
            assertExtractionWire(f.requests[2])
            assertEquals(2,f.requests[2].getJSONArray("messages").length())
            val prior=f.requests[2].fixtureCompletedTurns().getJSONObject(0)
            assertEquals(input.dialogue,prior.getString("userSpeech"))
            assertEquals("林栀点点头。",prior.getString("assistantReply"))
            assertFalse(next.dialogue in prior.toString())
            assertEquals(next.dialogue, f.requests[2].fixtureGenerationData().getJSONObject("currentTurn").getString("userSpeech"))
            assertFalse(f.requests[2].has("thinking"))
            assertFalse(f.requests[3].has("response_format"))
            assertEquals("蓝色外套",JSONObject(f.repo.stateBaseline(thread).owners.single().snapshot.json).getString("穿着"))
        }
    }

    @Test fun unsupportedProviderNeverRetriesOrSendsProseAndKeepsDraft()=runBlocking {
        for(status in listOf(400,422,413)) {
            Fixture(false).use { f->
                f.role()
                val thread=f.turn(null,"先说一句。","林栀合上书。")
                f.store.setStateEnabled(f.copy.id,true)
                val draft="原输入尚未发送"
                f.repo.saveEditor(LocalAiEditor(thread,draft,CreativeInput()))
                f.reject=if(status==413)400 else status
                if(status==413)f.code="context_length_exceeded"
                val error=runCatching{f.repo.ask(draft,thread,null).collect{}}.exceptionOrNull() as? ApiError
                assertNotNull(error);assertEquals(status,error!!.status)
                if(status!=413)assertTrue(error.message.orEmpty().contains("response_format=json_object"))
                else assertTrue(error.message.orEmpty().contains("上下文"))
                assertEquals(1,f.requests.size);assertExtractionWire(f.requests.single())
                assertEquals(2,f.repo.history(thread).size)
                assertEquals(draft,f.repo.editor().draft)
            }
        }
    }

    @Test fun blankOrWrongStructuredObjectStopsBeforeProseWithoutFallback()=runBlocking {
        for(raw in listOf(" \n\t ","""{"reply":"不该写入","stateChanges":[]}""")) {
            Fixture(false).use { f->
                f.role()
                val thread=f.turn(null,"先说一句。","林栀合上书。")
                f.store.setStateEnabled(f.copy.id,true)
                f.stageOne=raw
                val draft="保留我的原句"
                f.repo.saveEditor(LocalAiEditor(thread,draft,CreativeInput()))
                val error=runCatching{f.repo.ask(draft,thread,null).collect{}}.exceptionOrNull()
                assertTrue(error is ApiError)
                assertEquals(if (raw.isBlank()) 1 else 2, f.requests.size); f.requests.forEach(::assertExtractionWire)
                assertEquals(2,f.repo.history(thread).size)
                assertEquals(draft,f.repo.editor().draft)
            }
        }
    }

    @Test fun legacyLocalPlanCapturesStillParseButAreNotUsedForHistoryExtraction() {
        org.junit.Assume.assumeTrue("Requires two untouched local Qwen plan captures",
            InstrumentationRegistry.getArguments().getString("qwenDynamicPlanCapture")=="1")
        val baseline=StateBaseline(StateSchema.legacyCharacterDefaults(),listOf(
            StateOwner("fiction","林栀",StateScope.Role,StateSnapshot())))
        fun canonical(value:Any?):Any?=when(value) {
            is JSONObject -> value.keys().asSequence().sorted().associateWith { canonical(value.get(it)) }
            is JSONArray -> (0 until value.length()).map { canonical(value.get(it)) }
            else -> value
        }
        val schema=JSONObject(statePlanSchema(baseline))
        for(name in listOf("old-memory-off-history","fresh-empty-history")) {
            fun capture(kind:String):JSONObject=JSONObject(File(base.cacheDir,
                "dynamic-plan-"+name+"-"+kind+".json").readText(Charsets.UTF_8))
            val request=capture("request")
            assertEquals(canonical(schema),canonical(request.getJSONObject("format")))
            val system=request.getJSONArray("messages").getJSONObject(0).getString("content")
            assertTrue(RETIRED_PLANNING_RULE in system && RETIRED_PLANNING_PROTOCOL in system)
            assertTrue("角色:林栀 {}" in system)
            val result=capture("response")
            assertEquals("stop",result.getString("done_reason"))
            val parsed=inspectStatePlan(result.getJSONObject("message").getString("content"),baseline)
            assertNull(parsed.issue)
            val changes=requireNotNull(parsed.plan).changes
            if(name.startsWith("old")) {
                val change=changes.single()
                assertEquals("角色:林栀",change.target)
                assertEquals("/正在做的事",change.path)
                assertEquals("set",change.op)
                assertEquals("在图书馆门口散步",change.value)
            } else assertTrue(changes.isEmpty())
            assertEquals("{}",baseline.owners.single().snapshot.json)
        }
    }

    @Test fun disabledMemoryStillUsesOneOriginalPlainTransportCall()=runBlocking {
        Fixture(false).use { f->
            f.role()
            f.repo.ask("你好。",null,null).collect{}
            val request=f.requests.single()
            assertFalse(request.has("response_format"));assertFalse(request.fixtureIsExtraction())
            assertTrue(request.getBoolean("stream"))
        }
    }
}
