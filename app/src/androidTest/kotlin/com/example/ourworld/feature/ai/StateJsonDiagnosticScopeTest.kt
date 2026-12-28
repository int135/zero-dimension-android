package com.example.ourworld.feature.ai

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.espresso.Espresso.pressBack
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.feature.ai.state.StateSchema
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual isolated Compose controls: an ephemeral diagnostic never follows a different conversation. */
class StateJsonDiagnosticScopeTest {
    @get:Rule val ui=createComposeRule()
    private val base get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val button="creative.state-json"
    private val errorButton="creative.state-json-error"
    private val rawTag="creative.state-json-raw"
    private val closeTag="creative.state-json-close"
    private val reply="虚构正文。"

    private fun valid(name:String,value:String)=JSONObject().put("stateChanges",JSONArray().put(JSONObject()
        .put("target","角色:"+name).put("path","/穿着").put("op","set").put("value",value))).toString()

    private inner class Fixture:AutoCloseable {
        val nonce=UUID.randomUUID().toString()
        val dir=File(base.cacheDir,"state-diagnostic-scope-"+nonce).also{check(it.mkdir())}
        val context=object:ContextWrapper(base) {
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext():Context=this
            override fun getSharedPreferences(name:String,mode:Int)=base.getSharedPreferences("state-diagnostic-"+nonce+name,mode)
        }
        val store=CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply{isAccessible=true}.newInstance(context)
        val copyA=runBlocking{
            val copy=store.copies().first()
            store.saveCharacter(copy.id,null,"林栀","虚构甲副本同学")
            store.setStateEnabled(copy.id,true);store.setAutoOverview(copy.id,false)
            copy
        }
        val copyB=runBlocking{
            val id=store.createChapterCopy("虚构乙副本",false)
            store.saveCharacter(id,null,"陈默","虚构乙副本同学")
            store.setStateEnabled(id,true);store.setAutoOverview(id,false)
            store.select(copyA.id)
            store.copies().single{it.id==id}
        }
        @Volatile var aRaw=valid("林栀","甲初始校服")
        @Volatile var bRaw=valid("陈默","乙专属校服")
        @Volatile var blockA:CountDownLatch?=null
        val enteredA=CopyOnWriteArrayList<CountDownLatch?>()
        val returnedA=CopyOnWriteArrayList<CountDownLatch?>()
        val requests=CopyOnWriteArrayList<JSONObject>()
        private val api=ApiChat { endpoint->
            assertEquals("https://fixture.invalid/chat/completions",endpoint.toString())
            object:HttpsURLConnection(URL("https://fixture.invalid")){
                private val sink=ByteArrayOutputStream()
                override fun getOutputStream()=sink
                override fun getResponseCode()=200
                override fun getInputStream():InputStream{
                    val req=JSONObject(sink.toString("UTF-8"));requests+=req
                    if(req.fixtureIsExtraction()){
                        req.fixtureAssertExtractionRequest()
                        val who=req.fixtureGenerationData().getJSONArray("roles").getJSONObject(0).getString("name")
                        val response=if(who=="林栀"){
                            val value=aRaw;val gate=blockA
                            enteredA+=gate
                            if(gate!=null)check(gate.await(45,TimeUnit.SECONDS))
                            returnedA+=gate
                            value
                        } else bRaw
                        return req.fixtureReply(response)
                    }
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
        val a=CreativeRepository(store,model,copyA)
        val b=CreativeRepository(store,model,copyB)
        init {
            // The diagnostic fixture explicitly configures one writable field.
            val one=StateSchema(StateSchema.characterDefaults().fields.filter{it.path=="/穿着"})
            runBlocking {
                a.saveStateSchema(a.stateBaseline(null).schema,one)
                b.saveStateSchema(b.stateBaseline(null).schema,one)
            }
        }
        override fun close(){blockA?.countDown();store.close()}
    }

    private fun submit(text:String?="hi"){
        ui.waitUntil(10000){ui.onAllNodes(hasTestTag("creative.input") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        if(text!=null)ui.onNodeWithTag("creative.input").performTextReplacement(text)
        ui.waitUntil(10000){ui.onAllNodes(hasTestTag("creative.send") and isEnabled(),useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("creative.send",useUnmergedTree=true).performClick()
    }

    private fun openSuccess(){
        ui.waitUntil(10000){ui.onAllNodes(hasTestTag("creative.more") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("creative.more").performClick()
        ui.onNodeWithTag(button).assertIsEnabled().performClick()
    }

    private fun assertRaw(raw:String){
        ui.onNodeWithTag(rawTag,useUnmergedTree=true).assertTextEquals(raw)
    }

    private fun closeRaw(){ui.onNodeWithTag(closeTag).performClick()}

    private fun noDiagnosticInMore(){
        ui.onAllNodesWithTag(errorButton).assertCountEquals(0)
        ui.waitUntil(10000){ui.onAllNodes(hasTestTag("creative.more") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("creative.more").performClick()
        val nodes=ui.onAllNodesWithTag(button).fetchSemanticsNodes()
        if(nodes.isNotEmpty())ui.onNodeWithTag(button).assertIsNotEnabled()
        pressBack()
    }

    @Test fun failedRawIsClearedForRetryAndReplacedByCurrentSuccess() {
        Fixture().use { f->
            val old="  {\n  \"stateChanges\": [], \"notes\": \"甲旧格式错误标记\"\n}  "
            // Actual whitespace/newlines are intentionally significant to the diagnostic.
            f.aRaw=old
            val editor=ChatEditor()
            ui.setContent{WriteTheme{Chat(f.a,editor,{},null,{},{},Modifier,"虚构甲副本",{})}}
            submit()
            ui.waitUntil(15000){ui.onAllNodesWithTag(errorButton).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithTag(errorButton).performClick()
            assertRaw(old);closeRaw()
            ui.onNodeWithTag("creative.input").assertTextContains("hi")
            runBlocking{
                assertTrue(f.store.threads(f.copyA.id).isEmpty())
                assertEquals("hi",f.store.editor(f.copyA.id).creativeInput.dialogue)
            }
            val next=valid("林栀","甲本次有效校服")
            f.aRaw=next
            val gate=CountDownLatch(1);f.blockA=gate
            try{
                submit(null)
                ui.waitUntil(10000){f.enteredA.contains(gate)}
                ui.onAllNodesWithTag(errorButton).assertCountEquals(0)
                ui.onAllNodesWithTag(rawTag).assertCountEquals(0)
            } finally {gate.countDown()}
            ui.waitUntil(15000){ui.onAllNodesWithText(reply).fetchSemanticsNodes().isNotEmpty()}
            openSuccess();assertRaw(next);closeRaw()
            runBlocking{
                val thread=f.store.threads(f.copyA.id).single().id
                assertEquals(listOf("【我说】\nhi",reply),f.a.history(thread).map{it.text})
                assertEquals("甲本次有效校服",JSONObject(f.a.stateBaseline(thread).owners.single().snapshot.json).getString("穿着"))
            }
        }
    }

    @Test fun newConversationAndReopeningSavedChapterDoNotRestoreOldDiagnostic() {
        Fixture().use { f->
            val editor=ChatEditor()
            ui.setContent{WriteTheme{Chat(f.a,editor,{},null,{},{},Modifier,"虚构甲副本",{})}}
            val first=valid("林栀","甲一校服");f.aRaw=first;submit()
            ui.waitUntil(15000){ui.onAllNodesWithText(reply).fetchSemanticsNodes().isNotEmpty()}
            openSuccess();assertRaw(first);closeRaw()
            val firstThread=runBlocking{f.store.threads(f.copyA.id).single().id}
            runBlocking{f.store.renameThread(f.copyA.id,firstThread,"虚构旧章标记")}
            ui.onNodeWithContentDescription("新对话").performClick()
            ui.waitUntil(10000){editor.thread==null}
            noDiagnosticInMore()
            val next=valid("林栀","甲二校服");f.aRaw=next;submit("next")
            ui.waitUntil(15000){editor.thread!=null && editor.thread!=firstThread && ui.onAllNodesWithText(reply).fetchSemanticsNodes().isNotEmpty()}
            openSuccess();assertRaw(next);closeRaw()
            ui.onNodeWithContentDescription("历史对话").performClick()
            ui.waitUntil(10000){ui.onAllNodesWithText("虚构旧章标记").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText("虚构旧章标记").performClick()
            ui.waitUntil(10000){editor.thread==firstThread}
            noDiagnosticInMore()
        }
    }

    @Test fun leavingAndReturningToSameEditorDoesNotPersistDiagnostic() {
        Fixture().use { f->
            val visible=mutableStateOf(true)
            val editor=ChatEditor()
            val raw=valid("林栀","退出前临时校服");f.aRaw=raw
            ui.setContent{WriteTheme{if(visible.value)Chat(f.a,editor,{},null,{},{},Modifier,"虚构甲副本",{})}}
            submit()
            ui.waitUntil(15000){ui.onAllNodesWithText(reply).fetchSemanticsNodes().isNotEmpty()}
            openSuccess();assertRaw(raw);closeRaw()
            ui.runOnIdle{visible.value=false}
            ui.waitUntil(10000){ui.onAllNodesWithTag("creative.input").fetchSemanticsNodes().isEmpty()}
            ui.runOnIdle{visible.value=true}
            ui.waitUntil(10000){ui.onAllNodesWithText(reply).fetchSemanticsNodes().isNotEmpty()}
            noDiagnosticInMore()
        }
    }

    @Test fun lateResultFromOtherCopyCannotReplaceCurrentCopyDiagnostic() {
        Fixture().use { f->
            val selected=mutableStateOf(f.a)
            val oldEditor=ChatEditor();val newEditor=ChatEditor()
            ui.setContent{WriteTheme{
                val repo=selected.value
                // Deliberately reuse the composition location as the user changes the selected copy.
                Chat(repo,if(repo===f.a)oldEditor else newEditor,{},null,{},{},Modifier,
                    if(repo===f.a)"虚构甲副本" else "虚构乙副本",{})
            }}
            val delayed=CountDownLatch(1)
            f.aRaw=" {\"stateChanges\":[],\"notes\":\"甲迟到标记\"} "
            f.blockA=delayed
            try {
                submit("hi")
                ui.waitUntil(10000){f.enteredA.contains(delayed)}
                runBlocking{f.store.select(f.copyB.id)}
                ui.runOnIdle{selected.value=f.b}
                ui.waitUntil(10000){ui.onAllNodesWithContentDescription("选择或编辑副本：虚构乙副本").fetchSemanticsNodes().isNotEmpty()}
                ui.onAllNodesWithTag(errorButton).assertCountEquals(0)
                ui.onAllNodesWithTag(rawTag).assertCountEquals(0)
                val b=valid("陈默","乙本轮专属校服");f.bRaw=b
                submit("hi乙")
                ui.waitUntil(15000){ui.onAllNodesWithText(reply).fetchSemanticsNodes().isNotEmpty()}
                openSuccess();assertRaw(b);closeRaw()
                delayed.countDown()
                ui.waitUntil(10000){f.returnedA.contains(delayed)}
                // Even if the old flow returned after B completed, its raw response is not visible in B.
                ui.waitForIdle()
                ui.onAllNodesWithTag(errorButton).assertCountEquals(0)
                openSuccess();assertRaw(b);closeRaw()
                runBlocking{f.store.select(f.copyA.id)}
                ui.runOnIdle{selected.value=f.a}
                ui.waitUntil(10000){ui.onAllNodesWithContentDescription("选择或编辑副本：虚构甲副本").fetchSemanticsNodes().isNotEmpty()}
                noDiagnosticInMore()
            } finally {delayed.countDown()}
        }
    }

    @Test fun clearingOverviewAndTurningMemoryOffRevokeDiagnostic() {
        Fixture().use { f->
            val editor=ChatEditor()
            ui.setContent{WriteTheme{Chat(f.a,editor,{},null,{},{},Modifier,"虚构甲副本",{})}}
            val first=valid("林栀","清空前校服");f.aRaw=first;submit()
            ui.waitUntil(15000){ui.onAllNodesWithText(reply).fetchSemanticsNodes().isNotEmpty()}
            openSuccess();assertRaw(first);closeRaw()
            runBlocking{f.store.clearAllOverviews()}
            ui.waitForIdle()
            noDiagnosticInMore()
            val next=valid("林栀","关闭前校服");f.aRaw=next;submit("下一轮")
            ui.waitUntil(15000){f.requests.count{!it.fixtureIsExtraction()}==2 && ui.onAllNodesWithText(reply).fetchSemanticsNodes().isNotEmpty()}
            openSuccess();assertRaw(next);closeRaw()
            ui.onNodeWithTag("creative.role-memory").performClick()
            ui.onNodeWithText("关闭并清空").performClick()
            ui.waitUntil(10000){runBlocking{!f.store.stateEnabled(f.copyA.id)}}
            noDiagnosticInMore()
            submit("普通聊天")
            ui.waitUntil(15000){f.requests.count{!it.fixtureIsExtraction()}==3}
            noDiagnosticInMore()
            assertEquals(2,f.requests.count{it.fixtureIsExtraction()})
        }
    }
}
