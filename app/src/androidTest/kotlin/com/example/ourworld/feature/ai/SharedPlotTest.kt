package com.example.ourworld.feature.ai

import android.database.sqlite.SQLiteDatabase
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.write.novel.*
import com.example.write.Page
import com.example.write.isPlotCrossing
import kotlinx.coroutines.*
import org.json.*
import org.junit.*
import org.junit.Assert.*

/** Ephemeral synthetic copies only; no model, account, real story or app database. */
class SharedPlotTest {
    private lateinit var db:SQLiteDatabase
    private var message=0L
    private var tick=0L
    @Before fun setup(){
        db=SQLiteDatabase.create(null)
        db.setForeignKeyConstraintsEnabled(true)
        listOf(
            "CREATE TABLE copies(id TEXT PRIMARY KEY,selected INTEGER,auto_overview INTEGER NOT NULL DEFAULT 1,state_enabled INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE threads(id TEXT PRIMARY KEY,copy_id TEXT,title TEXT)",
            "CREATE TABLE messages(id INTEGER PRIMARY KEY,thread_id TEXT,role TEXT,body TEXT,complete INTEGER)",
            "CREATE TABLE creative_story_memory(thread_id TEXT PRIMARY KEY,through INTEGER DEFAULT 0,overview TEXT DEFAULT '',failure TEXT DEFAULT '',total TEXT DEFAULT '',total_key TEXT DEFAULT '')",
            "CREATE TABLE creative_state_turns(input_id INTEGER,reply_id INTEGER,problem TEXT)",
            "CREATE TABLE scene_conversations(id TEXT PRIMARY KEY,copy_id TEXT,place TEXT,title TEXT,created_tick INTEGER)",
            "CREATE TABLE scene_events(copy_id TEXT,tick INTEGER,place TEXT,conversation_id TEXT,turn TEXT,rewound INTEGER DEFAULT 0,PRIMARY KEY(copy_id,tick))",
            "INSERT INTO copies(id,selected,auto_overview) VALUES ('c',1,1),('z',0,1)",
            "INSERT INTO threads VALUES ('chapter','c','灯塔'),('other','z','其他')",
            "INSERT INTO scene_conversations VALUES ('dock-a','c','港口','会话一',1),('dock-b','c','港口','会话二',2)"
        ).forEach(db::execSQL)
        createNovelTables(db)
    }
    @After fun close(){ db.close() }
    private fun main(word:String,complete:Boolean=true,copy:String="c"){
        val thread=if(copy=="c") "chapter" else "other"
        val user=++message
        db.insertOrThrow("messages",null,values("id" to user,"role" to "user","thread_id" to thread,"body" to "观察","complete" to 1))
        val answer=++message
        db.insertOrThrow("messages",null,values("id" to answer,"role" to "assistant","thread_id" to thread,"body" to word,"complete" to if(complete)1 else 0))
        if(complete) db.recordCreativeNovelTurn(copy,user,answer)
    }
    private fun scene(word:String,session:String="dock-a"):Long{
        val id=++tick
        val obj=JSONObject().put("words","").put("replies",JSONArray().put(JSONObject().put("name","甲").put("text",word).put("state","私有状态")))
        db.insertOrThrow("scene_events",null,values("copy_id" to "c","tick" to id,"place" to "港口","conversation_id" to session,"turn" to obj.toString()))
        db.recordSceneNovelTurn("c",id,"turn-"+id,"",1)
        return id
    }
    private fun syncer(calls:MutableList<String>):SharedPlotSync=SharedPlotSync({db}) { batch ->
        val material=batch.facts.joinToString { it.text }
        assertFalse("私有状态" in material || "隐私私信" in material || "其他副本" in material)
        val markers=listOf("灯亮","开船","收信","靠岸","修灯").filter{it in material}.joinToString("；")
        calls.add(markers)
        PlotPair(batch.oldLocal+markers+"。",batch.version.total+markers+"。")
    }
    @Test fun migratedAndNewEvidenceShareOneCopyAndIndependentSessionScopes()=runBlocking {
        main("灯亮"); main("其他副本",copy="z")
        createSharedPlot(db) // backfill already committed materials, then continue using insertion triggers
        val calls=mutableListOf<String>();val worker=syncer(calls)
        assertTrue(worker.sync("c")); assertEquals("灯亮。",db.plotVersion("c").total)
        scene("开船");assertTrue(worker.sync("c"));main("收信");assertTrue(worker.sync("c"))
        scene("靠岸","dock-b"); assertTrue(worker.sync("c"))
        repeat(4){assertTrue(worker.sync("c"))}
        assertEquals(listOf("灯亮","开船","收信","靠岸"),calls)
        assertEquals("灯亮。开船。收信。靠岸。",db.plotVersion("c").total)
        assertEquals(listOf("开船。","靠岸。"),db.plotScenes("c").map { it.text })
        assertEquals("灯亮。收信。",db.queryList("SELECT overview FROM creative_story_memory"){getString(0)}.single())
        assertTrue(db.plotVersion("z").total.isEmpty())
        main("不完整",false)
        db.execSQL("INSERT INTO novel_material_order(copy_id,source,origin_id,part,legacy) VALUES('c',2,'隐私私信',0,0)")
        db.execSQL("INSERT INTO scene_events(copy_id,tick,place) VALUES('c',100,'港口')")
        assertTrue(worker.sync("c"));assertEquals(4,calls.size)
        assertTrue(isPlotCrossing(Page.STUDIO,Page.WORLD));assertTrue(isPlotCrossing(Page.WORLD,Page.STUDIO))
        assertFalse(isPlotCrossing(null,Page.STUDIO));assertFalse(isPlotCrossing(Page.WORLD,Page.WORLD))
        assertFalse(isPlotCrossing(Page.CONTACTS,Page.WORLD))
    }
    @Test fun optionalInvalidRoleStateNeverRemovesCompletedVisibleStoryOrAddsPrivateMetadata()=runBlocking {
        fun onlyStateFailed(word:String,complete:Boolean){
            val q=++message;val a=++message
            db.execSQL("INSERT INTO messages VALUES(?, 'chapter', 'user','观察',1)",arrayOf(q))
            db.execSQL("INSERT INTO messages VALUES(?, 'chapter', 'assistant',?,?)",arrayOf<Any>(a,word,if(complete)1 else 0))
            db.execSQL("INSERT INTO creative_state_turns VALUES(?,?, '私有状态')",arrayOf(q,a))
        }
        onlyStateFailed("灯亮",true)
        createSharedPlot(db)
        val calls=mutableListOf<String>();val worker=syncer(calls)
        assertTrue(worker.sync("c")); onlyStateFailed("修灯",true);assertTrue(worker.sync("c"))
        onlyStateFailed("不完整",false);assertTrue(worker.sync("c"))
        assertEquals(listOf("灯亮","修灯"),calls);assertEquals("灯亮。修灯。",db.plotVersion("c").total)
        assertTrue(db.queryList("SELECT seq FROM novel_material_order"){getLong(0)}.isEmpty())
    }
    @Test fun preMigrationSceneAndMultipleSlowBatchesKeepTheirOwnDeadlineAndCheckpoint()=runBlocking{
        // All three scenes exist in the old ledger before plot tables are created.
        scene("开船");scene("靠岸","dock-b");scene("修灯");createSharedPlot(db)
        var count=0;val calls=mutableListOf<String>()
        val worker=SharedPlotSync({db},batchMillis=1500,autoWindowMillis=12){ b ->
            count++;delay(50)
            if(count==2) throw PlotProblem(PlotIssue.WHITESPACE)
            calls+=b.facts.first().scope.id
            PlotPair("沿岸灯火。",b.version.total+"船进港。")
        }
        assertFalse(worker.sync("c",true));assertEquals(PlotCoverage(1,3,PlotIssue.WHITESPACE),db.plotCoverage("c"))
        assertFalse(worker.sync("c"));assertEquals(2,count)
        assertTrue(worker.sync("c",true));assertEquals(4,count)
        assertEquals(listOf("dock-a","dock-b","dock-a"),calls);assertEquals(PlotCoverage(3,3),db.plotCoverage("c"))
    }
    @Test fun manualFollowerCanFinishRemainingSlowLegacyBatchesButNeverRebillsAFailedInflightBatch()=runBlocking{
        scene("开船");scene("靠岸","dock-b");createSharedPlot(db)
        val entered=CompletableDeferred<Unit>();val go=CompletableDeferred<Unit>();var count=0
        val worker=SharedPlotSync({db},batchMillis=1500,autoWindowMillis=10){batch ->
            count++;entered.complete(Unit);go.await();PlotPair("开船。",batch.version.total+"船进港。")
        }
        val automatic=worker.request("c");withTimeout(2000){entered.await()}
        val manual=worker.request("c",true);assertSame(automatic,manual)
        delay(35);go.complete(Unit);assertTrue(manual.await());assertEquals(2,count)
        scene("修灯");val started=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var fails=0
        val broken=SharedPlotSync({db}){fails++;started.complete(Unit);release.await();throw PlotProblem(PlotIssue.FORMAT)}
        val auto=broken.request("c");withTimeout(2000){started.await()}
        assertSame(auto,broken.request("c",true));release.complete(Unit);assertFalse(auto.await());assertEquals(1,fails)
        assertEquals(PlotCoverage(2,3,PlotIssue.FORMAT),db.plotCoverage("c"))
    }
    @Test fun damagedLaterOldRecordDoesNotBlockAnEarlierValidScopeOrGetSkipped()=runBlocking{
        scene("开船");val bad=scene("靠岸","dock-b")
        db.execSQL("UPDATE scene_events SET turn=? WHERE tick=?",arrayOf<Any>("{}",bad))
        createSharedPlot(db);val calls=mutableListOf<String>();val worker=syncer(calls)
        assertFalse(worker.sync("c",true));assertEquals(listOf("开船"),calls)
        assertEquals(PlotCoverage(1,2,PlotIssue.SOURCE),db.plotCoverage("c"))
        assertEquals("开船。",db.plotVersion("c").total)
    }
    @Test fun retractMiddleEvenIfHeadUnchangedRetainsOnlyEarlierEvidence()=runBlocking{
        createSharedPlot(db);val calls=mutableListOf<String>();val worker=syncer(calls)
        main("灯亮");assertTrue(worker.sync("c"));val middle=scene("开船");assertTrue(worker.sync("c"))
        main("收信");assertTrue(worker.sync("c"));val head=db.plotVersion("c").head
        db.execSQL("UPDATE scene_events SET rewound=1,turn=NULL WHERE copy_id='c' AND tick=?",arrayOf(middle))
        assertEquals(head,db.plotVersion("c").head); assertEquals("灯亮。",db.plotVersion("c").total)
        assertTrue(worker.sync("c"));assertEquals("灯亮。收信。",db.plotVersion("c").total)
        assertEquals("",db.plotScenes("c").first().text)
    }
    @Test fun usedReferenceRejectsOtherCopiesOldAndRemovedTurns(){
        createSharedPlot(db)
        main("灯亮");db.execSQL("INSERT INTO creative_state_turns VALUES(1,2,NULL)")
        db.execSQL("INSERT INTO plot_reference VALUES(1,'全文','历史发送快照','早期快照')")
        assertEquals("历史发送快照",db.readUsedPlot("c","chapter")?.full)
        assertNull(db.readUsedPlot("z","chapter"))
        main("开船")
        assertEquals(false,db.readUsedPlot("c","chapter")?.recorded)
        db.execSQL("INSERT INTO creative_state_turns VALUES(3,4,NULL)")
        db.execSQL("INSERT INTO plot_reference VALUES(3,'','','')")
        assertEquals(PlotReference(),db.readUsedPlot("c","chapter"))
        db.execSQL("DELETE FROM messages WHERE id>=3")
        assertEquals("早期快照",db.readUsedPlot("c","chapter")?.early)
    }
    @Test fun sameIdBodyEditCannotLeaveStaleChapterOrFullOverview()=runBlocking {
        createSharedPlot(db);val calls=mutableListOf<String>();val worker=syncer(calls)
        main("开船");assertTrue(worker.sync("c"));val id=message
        db.execSQL("UPDATE messages SET body='修灯' WHERE id=?",arrayOf(id))
        assertEquals("",db.plotVersion("c").total)
        assertEquals("",db.queryList("SELECT overview FROM creative_story_memory"){getString(0)}.single())
        assertTrue(worker.sync("c"));assertEquals("修灯。",db.plotVersion("c").total)
        assertEquals("修灯。",db.queryList("SELECT overview FROM creative_story_memory"){getString(0)}.single())
    }
    @Test fun oneFlightStopWhileRunningInvalidatesAndManualRetriesOnlyOnDemand()=runBlocking{
        createSharedPlot(db); main("灯亮")
        val began=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var calls=0
        val worker=SharedPlotSync({db}){calls++;began.complete(Unit);release.await();PlotPair("灯亮。","灯亮。")}
        val first=worker.request("c");withTimeout(5000){began.await()}
        assertSame(first,worker.request("c"))
        db.execSQL("UPDATE copies SET auto_overview=0 WHERE id='c'")
        release.complete(Unit);assertFalse(first.await());assertTrue(db.plotVersion("c").total.isEmpty())
        assertFalse(worker.sync("c"));assertEquals(1,calls)
        db.execSQL("UPDATE copies SET auto_overview=1 WHERE id='c'")
        var attempts=0
        val retry=SharedPlotSync({db}){attempts++; if(attempts==1) null else PlotPair("灯亮。","灯亮。")}
        assertFalse(retry.sync("c"));assertFalse(retry.sync("c"));assertEquals(1,attempts)
        assertTrue(retry.sync("c",true));assertEquals(2,attempts);assertTrue(retry.sync("c"));assertEquals(2,attempts)
    }
    @Test fun deletingSourceDuringGenerationPreventsLateWrite()=runBlocking{
        createSharedPlot(db);val id=scene("开船")
        val begin=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val worker=SharedPlotSync({db}){begin.complete(Unit);release.await();PlotPair("开船。","开船。")}
        val task=worker.request("c");withTimeout(5000){begin.await()}
        db.execSQL("DELETE FROM scene_events WHERE copy_id='c' AND tick=?", arrayOf(id))
        release.complete(Unit);assertFalse(task.await());assertEquals("",db.plotVersion("c").total)
        assertEquals(0L,db.plotVersion("c").head)
    }
}
class SharedPlotTabsTest {
    @get:Rule val ui=createComposeRule()
    @Test fun actualTabClicksShowEachSessionWithoutMixingItsSynopsis(){
        ui.setContent {
            var tab by remember { mutableIntStateOf(0) }
            Column {
                PlotLibraryTabs(tab){tab=it}
                if(tab==2) PlotSceneList(listOf(PlotScene("港口","会话一","a","小船到港",false),
                    PlotScene("港口","会话二","b","",true)))
            }
        }
        ui.onNodeWithText("章节概要").assertIsSelected()
        ui.onNodeWithText("全文概要").performClick().assertIsSelected()
        ui.onNodeWithText("场景概要").performClick().assertIsSelected()
        ui.onNodeWithText("港口 · 会话一").assertExists()
        ui.onNodeWithText("小船到港").assertExists()
        ui.onNodeWithText("港口 · 会话二").assertExists()
        ui.onNodeWithText("有已完成的剧情待整理").assertExists()
        ui.onNodeWithText("全文概要").performClick()
        ui.onNodeWithText("小船到港").assertDoesNotExist()
    }
}
