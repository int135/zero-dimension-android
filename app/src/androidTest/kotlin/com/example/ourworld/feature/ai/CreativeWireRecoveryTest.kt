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
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CreativeWireRecoveryTest {
    @get:Rule val ui=createComposeRule()
    @Test fun pendingSynopsisCannotEatDraftOrBlockManualSuccessfulSend()=exercise(false)
    @Test fun whitespaceKeepsDraftAndOnlyOrdinarySendMayRetry()=exercise(true)
    private fun exercise(whitespace:Boolean){
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val nonce=UUID.randomUUID().toString()
        val dir=File(base.cacheDir,"wire-fixture-"+nonce).also { check(it.mkdir()) }
        val isolated=object:ContextWrapper(base){
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext():Context=this
            override fun getSharedPreferences(name:String,mode:Int)=base.getSharedPreferences("wire-test-"+nonce+"-"+name,mode)
        }
        val ctor=CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply{isAccessible=true}
        val store=ctor.newInstance(isolated);val copy=runBlocking{
            val fresh=store.copies().first()
            store.updateCopy(fresh.id,fresh.name,true)
            store.setAutoOverview(fresh.id,true)
            fresh.copy(recall=true)
        }
        val chapter=runBlocking{
            val q=store.startReply(copy.id,null,"先看灯塔",false,emptyList(),null,false)
            store.finishReply(copy.id,q,"灯塔亮了。",true,emptySet(),null,true)
            // Previous failed summary attempt, no saved overview. Visiting or sending must not bill again.
            assertFalse(SharedPlotSync({store.writableDatabase}){null}.sync(copy.id))
            q.threadId
        }
        val calls=AtomicInteger()
        val payloads=java.util.Collections.synchronizedList(mutableListOf<org.json.JSONObject>())
        val fake=ApiChat {
            val body=if(calls.getAndIncrement()==0)
                org.json.JSONObject().put("choices",org.json.JSONArray().put(org.json.JSONObject()
                    .put("message",org.json.JSONObject().put("role","assistant").put("content",if(whitespace)"  \n" else org.json.JSONObject.NULL))
                    .put("finish_reason","stop"))).toString()
            else if(whitespace) """{"choices":[{"message":{"role":"assistant","content":"新的可见正文。"},"finish_reason":"stop"}]}"""
            else """data: {"choices":[{"delta":{},"message":{"role":"assistant","content":"新的可见正文。"},"finish_reason":"stop"}]}
            
            data: [DONE]
            """.trimIndent()
            object:HttpsURLConnection(URL("https://fixture.invalid")){
                private val sink=ByteArrayOutputStream()
                override fun getOutputStream()=sink
                override fun getResponseCode()=200
                override fun getInputStream()=body.byteInputStream().also{payloads+=org.json.JSONObject(sink.toString("UTF-8"))}
                override fun connect()=Unit
                override fun disconnect()=Unit
                override fun usingProxy()=false
                override fun getCipherSuite()="irrelevant"
                override fun getLocalCertificates():Array<Certificate>?=null
                override fun getServerCertificates()=emptyArray<Certificate>()
            }
        }
        val client=LocalModelClient(isolated,AiProfile(address="https://fixture.invalid",model="test",enabled=true,hasKey=true),fake){_,_->"synthetic"}
        val repo=CreativeRepository(store,client,copy)
        ui.setContent { WriteTheme { Chat(repo,remember { ChatEditor() },{},null,{},{},Modifier,"合成副本",{}) } }
        val send=ui.onNodeWithTag("creative.send",useUnmergedTree=true)
        val field=ui.onNodeWithTag("creative.input")
        ui.waitUntil(10000){ui.onAllNodes(hasTestTag("creative.input") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        field.performTextReplacement("测试草稿保持不变")
        ui.waitUntil(10000){ui.onAllNodes(hasTestTag("creative.send") and isEnabled(),useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
        send.performClick()
        ui.waitUntil(10000){ui.onAllNodesWithText(if(whitespace)"正文只有空白" else "返回的聊天正文为空",substring=true).fetchSemanticsNodes().isNotEmpty()}
        field.assertTextContains("测试草稿保持不变")
        ui.onNodeWithText("目前没有可用的已存概要",substring=true).assertExists()
        assertEquals(1,calls.get());assertEquals(2,runBlocking { repo.history(chapter).size })
        runBlocking { repo.setAutoOverview(false) } // no follow-up summarization; isolate normal second send.
        ui.onNodeWithTag("creative.nonstream-retry").assertDoesNotExist()
        send.performClick()
        ui.waitUntil(10000){ ui.onAllNodesWithText("新的可见正文。").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2,calls.get());assertEquals(4,runBlocking{repo.history(chapter).size})
        assertEquals(true,payloads[0].getBoolean("stream"))
        assertTrue(payloads[1].getBoolean("stream"))
        assertEquals(payloads[0].getString("model"),payloads[1].getString("model"))
        assertEquals(payloads[0].getJSONArray("messages").toString(),payloads[1].getJSONArray("messages").toString())
    }
}
