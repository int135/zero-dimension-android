package com.example.ourworld.feature.ai

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.feature.ai.state.currentStateSchema
import com.example.write.WriteTheme
import com.example.write.localai.AiProfile
import com.example.write.localai.ApiChat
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

/** Reproduce the reported wrapper shape without any actual user characters or story material. */
class StateJsonWrapperUiTest {
    @get:Rule val ui=createComposeRule()
    private val base get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val names=listOf("测试甲","测试乙","测试丙","测试丁")
    private val profile="虚构中性测试角色，仅验证状态包结构。"
    private val reply="测试甲合上书。"
    private val expected=names.associateWith { name ->
        JSONObject().put("位置","测试地点-"+name).put("穿着","测试外套-"+name)
            .put("身体状况","正常").put("情绪","平静").put("动作","读书")
    }
    private val changes=JSONArray().also{ out ->
        for((name,state) in expected) for(field in state.keys()) out.put(JSONObject()
            .put("target","角色:"+name).put("path","/"+field).put("op","set").put("value",state.get(field)))
    }
    private val wrapped=JSONObject().put("type","json_object").put("stateChanges",changes).toString(2)
    private fun canonical(value:Any?):Any?=when(value){
        is JSONObject -> value.keys().asSequence().sorted().associateWith{canonical(value.get(it))}
        is JSONArray -> (0 until value.length()).map{canonical(value.get(it))}
        else -> value
    }
    @Test fun fourRolesTwentyFieldsWithEchoedRootMarker() {
        val legacy=InstrumentationRegistry.getArguments().getString("expectLegacyRejection")=="1"
        exercise(wrapped, !legacy, if(legacy)"old" else "fixed")
    }
    @Test fun unmarkedTwentyFieldsStillWork() {
        exercise(JSONObject().put("stateChanges",changes).toString(2),true,"unmarked")
    }
    @Test fun wrongMarkerStillBlocksAllTwentyFields() {
        exercise(JSONObject(wrapped).put("type","json_schema").toString(2),false,"wrong-type")
    }
    @Test fun markedPacketWithExtraRootKeyStillBlocksAllTwentyFields() {
        exercise(JSONObject(wrapped).put("notes","虚构额外字段").toString(2),false,"extra-notes")
    }
    @Test fun markedPacketWithOneInvalidValueNeverPartiallyWritesNineteenOthers() {
        val packet=JSONObject(wrapped)
        val operations=packet.getJSONArray("stateChanges")
        operations.getJSONObject(operations.length()-1).put("value",true)
        exercise(packet.toString(2),false,"bad-last-value","状态值类型或范围不符")
    }
    @Test fun markedPacketWithDuplicateOperationNeverPartiallyWrites() {
        val packet=JSONObject(wrapped)
        val operations=packet.getJSONArray("stateChanges")
        operations.put(JSONObject(operations.getJSONObject(0).toString()))
        exercise(packet.toString(2),false,"duplicate","存在重复目标与字段或重复键")
    }
    @Test fun markedPacketMissingOneFieldBlocksAllNineteenOthers() {
        val packet=JSONObject(wrapped)
        val operations=packet.getJSONArray("stateChanges")
        val missing=operations.getJSONObject(operations.length()-1)
        val path=missing.getString("path")
        packet.put("stateChanges",JSONArray((0 until operations.length()-1).map { operations.get(it) }))
        exercise(packet.toString(2),false,"missing-one","缺少必填状态字段 1 项")
    }
    @Test fun markedEmptyArrayCannotInitializeWritableRoles() {
        exercise(JSONObject(wrapped).put("stateChanges",JSONArray()).toString(2),false,
            "missing-all","缺少必填状态字段 20 项")
    }
    private fun exercise(raw:String,accept:Boolean,label:String,
                         expectedError:String="JSON 格式或字段结构不符合协议") {
        assertEquals(20,changes.length())
        val nonce=UUID.randomUUID().toString()
        val dir=File(base.cacheDir,"wrapper-ui-"+nonce).also{check(it.mkdir())}
        val context=object:ContextWrapper(base){
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext():Context=this
            override fun getSharedPreferences(name:String,mode:Int)=base.getSharedPreferences("wrapper-ui-"+nonce+name,mode)
        }
        val store=CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply{isAccessible=true}.newInstance(context)
        val copy=runBlocking{
            val fresh=store.copies().first()
            names.forEach{ store.saveCharacter(fresh.id,null,it,profile) }
            store.setStateEnabled(fresh.id,true)
            store.setAutoOverview(fresh.id,false)
            fresh
        }
        val requests=CopyOnWriteArrayList<JSONObject>()
        val staged=CopyOnWriteArrayList<JSONObject>()
        fun states(thread:String?)= runBlocking {
            JSONObject().also{ result ->
                store.storyState(copy.id,thread,true).owners.forEach{name->
                    result.put(name.name,JSONObject(name.snapshot.json))
                }
            }
        }
        val api=ApiChat { endpoint ->
            assertEquals("https://fixture.invalid/chat/completions",endpoint.toString())
            object:HttpsURLConnection(URL("https://fixture.invalid")){
                private val sink=ByteArrayOutputStream()
                override fun getOutputStream()=sink
                override fun getResponseCode()=200
                override fun getInputStream():InputStream{
                    val req=JSONObject(sink.toString("UTF-8"));requests+=req
                    if(req.fixtureIsExtraction()){
                        req.fixtureAssertExtractionRequest()
                        assertEquals(4,req.fixtureGenerationData().getJSONArray("roles").length())
                        assertEquals(0,req.fixtureCompletedTurns().length())
                        assertEquals("hi", req.fixtureGenerationData().getJSONObject("currentTurn").getString("userSpeech"))
                        assertFalse("hi" in req.fixtureCompletedTurns().toString())
                        return req.fixtureReply(raw)
                    }
                    assertFalse(req.has("response_format"))
                    assertFalse("stateChanges" in req.fixtureSystem())
                    staged+=states(null)
                    assertTrue(runBlocking{store.threads(copy.id).isEmpty()})
                    return req.fixtureReply(reply)
                }
                override fun connect()=Unit
                override fun disconnect()=Unit
                override fun usingProxy()=false
                override fun getCipherSuite()="test"
                override fun getLocalCertificates():Array<Certificate>?=null
                override fun getServerCertificates()=emptyArray<Certificate>()
            }
        }
        val model=LocalModelClient(context,AiProfile(address="https://fixture.invalid",model="fixture",enabled=true,hasKey=true),api){_,_->"fictional"}
        val repository=CreativeRepository(store,model,copy)
        val nativeSchema=runBlocking{JSONObject(currentStateSchema(repository.stateBaseline(null),fullSnapshot=true))}
        ui.setContent { WriteTheme { Chat(repository,remember{ChatEditor()},{},null,{},{},Modifier,"虚构格式副本",{}) } }
        val input=ui.onNodeWithTag("creative.input")
        ui.waitUntil(10000){ui.onAllNodes(hasTestTag("creative.input") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        input.performTextReplacement("hi")
        ui.waitUntil(10000){ui.onAllNodes(hasTestTag("creative.send") and isEnabled(),useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("creative.send",useUnmergedTree=true).performClick()
        if(accept) ui.waitUntil(15000){ui.onAllNodesWithText(reply).fetchSemanticsNodes().isNotEmpty()}
        else ui.waitUntil(15000){ui.onAllNodesWithText(expectedError,substring=true).fetchSemanticsNodes().isNotEmpty()}
        ui.waitForIdle()
        val proof=JSONObject().put("input","hi").put("accepted",accept).put("modelPublicContent",raw)
            .put("requests",JSONArray(requests.toList())).put("nativeSchema",nativeSchema)
        val thread=runBlocking{store.threads(copy.id).singleOrNull()?.id}
        val state=states(thread)
        proof.put("finalState",state)
        val history=runBlocking{thread?.let{repository.history(it)}.orEmpty()}
        proof.put("history",JSONArray(history.map{it.text}))
        val editor=runBlocking{store.editor(copy.id).creativeInput.dialogue}
        proof.put("draft",editor)
        assertEquals(if(label=="duplicate") 1 else 2,requests.size)
        if (!accept) assertTrue(requests.all { it.fixtureIsExtraction() })
        if(accept){
            assertNotNull(thread)
            assertEquals(canonical(JSONObject(expected)),canonical(state))
            assertEquals(canonical(state),canonical(staged.single()))
            proof.put("beforeProseState",staged.single())
            assertEquals(listOf("【我说】\nhi",reply),history.map{it.text})
            assertTrue(history.last().complete)
            assertEquals("",editor)
            val messages=requests[1].getJSONArray("messages")
            assertEquals("hi",JSONObject(messages.getJSONObject(messages.length()-1).getString("content")).getString("userSpeech"))
            ui.onNodeWithTag("creative.more",useUnmergedTree=true).performClick()
            ui.onNodeWithTag("creative.state-json",useUnmergedTree=true).performClick()
        }else{
            assertNull(thread);assertTrue(staged.isEmpty())
            assertTrue(names.all{state.getJSONObject(it).length()==0})
            assertEquals("hi",editor);input.assertTextContains("hi")
            proof.put("error",expectedError)
            ui.onNodeWithTag("creative.state-json-error",useUnmergedTree=true).performClick()
        }
        ui.onNodeWithTag("creative.state-json-raw",useUnmergedTree=true).assertTextEquals(raw)
        ui.onNodeWithTag("creative.state-json-copy",useUnmergedTree=true).performClick()
        val clipboard=base.getSystemService(ClipboardManager::class.java)
        ui.runOnIdle{
            assertEquals(raw,clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            clipboard.clearPrimaryClip()
        }
        ui.onNodeWithTag("creative.state-json-close",useUnmergedTree=true).performClick()
        proof.put("diagnosticRaw",raw)
        File(base.cacheDir,"full-state-marker-"+label+"-proof.json").writeText(proof.toString(2),Charsets.UTF_8)
        store.close()
    }
}
