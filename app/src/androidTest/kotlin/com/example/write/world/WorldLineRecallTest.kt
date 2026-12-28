package com.example.write.world

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.feature.ai.*
import com.example.write.ToolbarProbe
import com.example.write.WriteTheme
import com.example.write.novel.recordSceneNovelTurn
import com.example.write.novel.recordCreativeNovelTurn
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Long-press real scene bubbles backed by an isolated SQLite file; no normal app DB, network or model. */
@RunWith(AndroidJUnit4::class)
class WorldLineRecallTest {
    @get:Rule val compose = createComposeRule()

    @Test fun durablePerBubbleRecallKeepsSiblingProseAndProvenanceAndRejectsOldPlot() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(app.cacheDir, "scene-recall-" + UUID.randomUUID()).apply { check(mkdir()) }
        val context = object : ContextWrapper(app) { override fun getNoBackupFilesDir() = dir }
        val constructor = CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }
        val sqlStore = constructor.newInstance(context) // bypass shared singleton entirely
        val file = File(dir, "ai-creative.db")
        try {
            val db = sqlStore.writableDatabase
            assertEquals(file.canonicalPath, File(db.path).canonicalPath)
            val wdb = WorldDatabase(sqlStore)
            val repo = WorldRepository(wdb) { error("Recall must not invoke a model") }
            db.execSQL("INSERT INTO copies(id,name,selected,auto_overview) VALUES ('c','测试副本',1,1),('z','另一副本',0,1)")
            val cast = listOf("温良", "苏澄").map { name ->
                runBlocking { sqlStore.saveCharacter("c", null, name, "") }!!.let { WorldRole(it.name,"",it.id) }
            }
            val main = WorldPresets.main
            val active = defaultConversation(main)
            val other = active.copy(id="other", name="旁边会话")
            db.writeConversation("c",active); db.writeConversation("c",other); db.writeConversation("z",active)
            val init = values("copy_id" to "c","places" to """["主线"]""","place" to main,"goal" to "", "notes" to "", "casts" to "{}", "event_high_water" to 9L)
            db.insertOrThrow("scene_settings",null,init)
            fun seed(copy:String,tick:Long,chat:String,words:String,lines:List<String>,states:Map<String,String> = emptyMap()):WorldTurn {
                val t=WorldTurn("turn$tick",main,words,lines.mapIndexed { i,v -> WorldReply(cast[i].name,v,cast[i].id) },
                    tick,"",cast.map{it.id},chat,roleStates=states)
                db.insertOrThrow("scene_events",null,values("copy_id" to copy,"tick" to tick,"place" to main,
                    "clock_label" to "", "witnesses" to org.json.JSONArray(t.witnesses).toString(),
                    "turn" to encodeTurn(t), "conversation_id" to chat))
                db.recordSceneNovelTurn(copy,tick,t.id,words,t.replies.size)
                return t
            }
            db.execSQL("INSERT INTO threads(id,copy_id,title,updated,story_order) VALUES('chapter','c','第一章',1,1)")
            fun prose(words:String):Long {
                val q=db.insertOrThrow("messages",null,values("thread_id" to "chapter","role" to "user","body" to "写下", "complete" to 1))
                val a=db.insertOrThrow("messages",null,values("thread_id" to "chapter","role" to "assistant","body" to words,"complete" to 1))
                db.recordCreativeNovelTurn("c",q,a)
                return a
            }
            val prefix=prose("旧章节正文")
            check(db.storePlotBatch("c",db.plotBatch("c",db.plotVersion("c"))!!,PlotPair("早期概要","早期全文"),false))
            val t = seed("c",3,active.id,"留下我的提问", listOf("撤掉蓝水晶","留下白纸船"))
            seed("c",4,other.id,"同场其他会话",listOf("保留旁支"),mapOf(cast[0].id to "旁支快照"))
            seed("c",5,active.id,"后文",listOf("后轮发言"),mapOf(cast[0].id to "过期状态"))
            seed("z",3,active.id,"其他副本",listOf("另外世界"))
            db.execSQL("""INSERT INTO novel_chapters VALUES('accepted','c','已成章','保留正文',0,3,'token','[]')""")
            fun parts() = db.queryList("SELECT part,seq FROM novel_material_order WHERE copy_id='c' AND source=1 AND origin_id='turn3' ORDER BY part"){ getInt(0) to getLong(1) }.toMap()
            fun raw(copy:String,tick:Long) = db.queryList("SELECT turn FROM scene_events WHERE copy_id=? AND tick=?",arrayOf(copy,tick.toString())){ getString(0) }.singleOrNull()
            val startParts = parts()
            val latest=prose("后来独立写下的正文")
            val batch = db.plotBatch("c", db.plotVersion("c"))!!
            check(db.storePlotBatch("c",batch,PlotPair("撤掉蓝水晶","撤掉蓝水晶"),false))
            val delayed = db.plotBatch("c",db.plotVersion("c"))!!
            while (!db.plotVersion("c").current) {
                val pending=db.plotBatch("c",db.plotVersion("c"))!!
                check(db.storePlotBatch("c",pending,PlotPair("被污染的章节镜像","撤掉蓝水晶"),false))
            }
            db.execSQL("UPDATE creative_story_memory SET total_key='stale',total='撤掉蓝水晶' WHERE thread_id='chapter'")
            val toolbar = ToolbarProbe()
            val resume = object : WorldResume {
                override fun read() = WorldAddress("c",main,active.id)
                override fun write(value:WorldAddress) = Unit
            }
            compose.setContent {
                val scope = rememberCoroutineScope()
                val ui = remember { WorldController(scope, WorldDrafts(), repo, resume) }
                LaunchedEffect(ui){ui.load()}
                WriteTheme { CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides toolbar){WorldContent(ui,{},{})} }
            }
            fun confirm(text:String, message:String, cancel:Boolean=false) {
                compose.waitUntil(8000){compose.onAllNodesWithTag("world.history").fetchSemanticsNodes().isNotEmpty()}
                compose.onNodeWithTag("world.history").performScrollToNode(hasText(text))
                compose.onNodeWithText(text).performTouchInput { longClick() }
                compose.waitUntil(5000){toolbar.provider!=null}
                compose.runOnIdle{toolbar.choose("撤回这条消息")}
                compose.onNodeWithText(message).assertExists()
                if(cancel) compose.onNodeWithContentDescription("关闭面板").performClick()
                else compose.onNodeWithTag("world.confirm").performClick()
                compose.waitUntil(6000){compose.onAllNodesWithTag("world.overlay").fetchSemanticsNodes().isEmpty()}
            }
            confirm("撤掉蓝水晶","将从数据库删除「温良」的这条回复。",true)
            assertEquals(startParts,parts())
            val stale = runBlocking { repo.load().active!! }
            val first = JSONObject(raw("c",3)!!)
            assertEquals("留下白纸船",sceneReplyAtPart(first,2)!!.getString("text"))
            confirm("撤掉蓝水晶","将从数据库删除「温良」的这条回复。")
            val keep = JSONObject(raw("c",3)!!)
            assertNull(sceneReplyAtPart(keep,1))
            assertEquals("留下白纸船",sceneReplyAtPart(keep,2)!!.getString("text"))
            assertEquals(startParts - 1,parts())
            assertFalse(raw("c",3)!!.contains("撤掉蓝水晶"))
            assertFalse(raw("c",5)!!.contains("过期状态"))
            assertTrue(raw("c",4)!!.contains("旁支快照"))
            assertEquals(prefix to "早期概要",db.queryList("SELECT through,overview FROM creative_story_memory WHERE thread_id='chapter'") {getLong(0) to getString(1)}.single())
            assertEquals("",db.queryList("SELECT total FROM creative_story_memory WHERE thread_id='chapter'"){getString(0)}.single())
            assertEquals("后来独立写下的正文",db.queryList("SELECT body FROM messages WHERE id=?",arrayOf(latest.toString())){getString(0)}.single())
            assertFalse(db.storePlotBatch("c",delayed,PlotPair("不该回填","撤掉蓝水晶"),false))
            val current = runBlocking { repo.load().active!! }
            val prompt = current.request("接着呢",null,true).messages.joinToString { it.text }
            assertFalse("撤掉蓝水晶" in prompt)
            assertFalse("撤掉蓝水晶" in current.mainline)
            assertTrue("留下白纸船" in prompt)
            assertTrue(runBlocking{runCatching{repo.recallLine(stale,t.line("c",cast[1].id))}.isFailure})
            confirm("留下白纸船","将从数据库删除「苏澄」的这条回复。")
            assertEquals(startParts.filterKeys { it==0 },parts())
            val userOnly = db.plotBatch("c",db.plotVersion("c"))!!
            assertTrue(userOnly.facts.first().text.contains("留下我的提问"))
            assertFalse(userOnly.facts.first().text.contains("留下白纸船"))
            confirm("留下我的提问","将从数据库删除你的这条消息。")
            assertNull(raw("c",3)); assertTrue(parts().isEmpty())
            assertTrue(raw("z",3)!!.contains("另外世界")); assertTrue(raw("c",5)!!.contains("后轮发言"))
            assertEquals("保留正文",db.queryList("SELECT body FROM novel_chapters"){getString(0)}.single())
            assertEquals(9L,runBlocking { repo.load().active!!.tick })
        } finally {
            sqlStore.close()
            SQLiteDatabase.deleteDatabase(file)
            dir.delete()
        }
    }
}
