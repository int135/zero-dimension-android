package com.example.ourworld.feature.ai

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.LocalModelClient
import com.example.write.WriteTheme
import com.example.write.localai.AiProfile
import com.example.write.localai.ApiChat
import com.example.write.novel.recordSceneNovelTurn
import com.example.write.world.WorldConversation
import com.example.write.world.writeConversation
import java.io.*
import java.net.URL
import java.security.cert.Certificate
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PlotRecoveryDialogTest {
    @get:Rule val ui=createComposeRule()
    @Test fun oldSceneDiagnosticAndResumedManualRetryAreShownOnBothActualTabs(){
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(base.cacheDir,"plot-recovery-"+UUID.randomUUID()).also{check(it.mkdir())}
        val isolated=object:ContextWrapper(base){
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext():Context=this
        }
        val ctor=CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply{isAccessible=true}
        val store=ctor.newInstance(isolated);val copy=runBlocking{store.copies().first().also { store.setAutoOverview(it.id,true) }}
        SQLiteDatabase.create(null).use { old ->
            old.execSQL("CREATE TABLE plot_attempt(copy_id TEXT PRIMARY KEY,head INTEGER,through_seq INTEGER,epoch INTEGER)")
            old.execSQL("INSERT INTO plot_attempt VALUES('old',15,7,1)")
            store.onUpgrade(old,23,24)
            assertEquals(listOf("7:"),old.queryList("SELECT through_seq,issue FROM plot_attempt"){getString(0)+":"+getString(1)})
        }
        val db=store.writableDatabase
        db.writeConversation(copy.id,WorldConversation("default:旧港","旧港","会话 1",null,0))
        db.writeConversation(copy.id,WorldConversation("later","新街","会话 1",null,2))
        listOf("旧港","新街").forEachIndexed { index,place ->
            val tick=index+1L
            db.insertOrThrow("scene_events",null,values("copy_id" to copy.id,"tick" to tick,"place" to place,
                "conversation_id" to if(index==0)null else "later","witnesses" to "[]","clock_label" to "",
                "turn" to JSONObject().put("words","合成地点记录").put("replies",JSONArray().put(
                    JSONObject().put("name","测试者").put("text", "到达"+place+"。").put("state","不应传给概要"))).toString()))
            db.recordSceneNovelTurn(copy.id,tick,"old-"+index,"合成地点记录",1,legacy=true)
        }
        val sent=java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
        val api=ApiChat { object:HttpsURLConnection(URL("https://fixture.invalid")){
            private val sink=ByteArrayOutputStream()
            override fun getOutputStream()=sink
            override fun getResponseCode()=200
            override fun getInputStream():InputStream {
                val payload=JSONObject(sink.toString("UTF-8"));sent+=payload
                val text=when(sent.size){1->"【本段概要】旧港的船到岸。\n【全文概要】船到达了旧港。";2->"  \n";else->"【本段概要】船员到新街。\n【全文概要】到旧港后，船员前往新街。"}
                return JSONObject().put("choices",JSONArray().put(JSONObject().put("message",JSONObject().put("role","assistant").put("content",text))
                    .put("finish_reason","stop"))).toString().byteInputStream()
            }
            override fun connect()=Unit
            override fun disconnect()=Unit
            override fun usingProxy()=false
            override fun getCipherSuite()="unused"
            override fun getLocalCertificates():Array<Certificate>?=null
            override fun getServerCertificates()=emptyArray<Certificate>()
        } }
        val model=LocalModelClient(isolated,AiProfile(address="https://fixture.invalid",model="mock",hasKey=true,enabled=true),api){_,_->"synthetic"}
        val work=SharedPlotSync({db}) { generatePlotPair(model,it) }
        val repo=CreativeRepository(store,model,copy,synopsis=work)
        ui.setContent { WriteTheme { CreativeStoryLibraryDialog(repo,rememberCoroutineScope()){} } }
        fun waitFor(text:String){ui.waitUntil(10000){ui.onAllNodesWithText(text,substring=true).fetchSemanticsNodes().isNotEmpty()}}
        ui.onNodeWithText("场景概要").performClick();waitFor("0 / 2");ui.onNodeWithText("更新剧情概要").performClick()
        waitFor("概要请求只收到了空白字符");ui.onNodeWithText("已整理 1 / 2 轮完整剧情").assertExists()
        assertEquals(2,sent.size)
        ui.onNodeWithText("全文概要").performClick();waitFor("概要请求只收到了空白字符")
        ui.onNodeWithText("重试未整理部分").performClick();waitFor("已整理 2 / 2");ui.onNodeWithText("到旧港后，船员前往新街。").assertExists()
        assertEquals(3,sent.size);assertFalse(sent.any{it.has("response_format") || it.getBoolean("stream")})
        assertTrue("旧档，跨线路先后未知" in sent.first().toString())
        assertTrue(sent.all {"不应传给概要" !in it.toString()})
        assertTrue("新街" in sent.last().toString() && "到达旧港" !in sent.last().getJSONArray("messages").getJSONObject(1).getString("content").substringAfter("completedTurns"))
    }
}
