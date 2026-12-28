package com.example.ourworld.feature.ai

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.LocalModelClient
import com.example.write.WriteTheme
import com.example.write.localai.*
import com.example.write.contacts.ContactDatabase
import com.example.write.contacts.ContactKey
import com.example.write.contacts.privateMessages
import com.example.write.world.WorldDatabase
import java.io.*
import java.net.URL
import java.security.cert.Certificate
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Exercises actual overview UI, real SQLite transactions and ApiChat non-stream decoder, offline. */
class PlotQuotaAndRecoveryTest {
    @get:Rule val ui=createComposeRule()
    private val base get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun proof(name:String) {
        val bitmap=InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(base.cacheDir,name).outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
        bitmap.recycle()
    }
    private inner class Fixture:AutoCloseable {
        val id=UUID.randomUUID().toString()
        val dir=File(base.cacheDir,"plot-quota-"+id).also{check(it.mkdir())}
        val ctx=object:ContextWrapper(base) {
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext():Context=this
            override fun getSharedPreferences(n:String,m:Int)=base.getSharedPreferences("plot-quota-"+id+n,m)
        }
        val store=CreativeStore::class.java.getDeclaredConstructor(Context::class.java).apply{isAccessible=true}.newInstance(ctx)
        val copy=runBlocking{
            val first=store.copies().first()
            assertFalse(first.recall);assertFalse(store.autoOverview(first.id));assertFalse(store.stateEnabled(first.id))
            val id=store.createAndSelect("明确开启概要的测试副本",true)
            store.setAutoOverview(id,true)
            store.copies().first{it.id==id}
        }
        var content="【本段概要】船靠岸。\n【全文概要】船到达旧港。"
        var finish="stop"
        var creativeContent:String?=null
        val sent=java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
        val api=ApiChat{object:HttpsURLConnection(URL("https://fixture.invalid")){
            private val sink=ByteArrayOutputStream()
            override fun getOutputStream()=sink
            override fun getResponseCode()=200
            override fun getInputStream():InputStream {
                val request=JSONObject(sink.toString("UTF-8"));sent+=request
                val answer=if(request.optBoolean("stream")) this@Fixture.creativeContent?:this@Fixture.content else this@Fixture.content
                return JSONObject().put("choices",JSONArray().put(JSONObject()
                    .put("message",JSONObject().put("role","assistant").put("content",answer))
                    .put("finish_reason",finish))).toString().byteInputStream()
            }
            override fun connect()=Unit
            override fun disconnect()=Unit
            override fun usingProxy()=false
            override fun getCipherSuite()="fixture"
            override fun getLocalCertificates():Array<Certificate>?=null
            override fun getServerCertificates()=emptyArray<Certificate>()
        }}
        val model=LocalModelClient(ctx,AiProfile(address="https://fixture.invalid",model="mock",hasKey=true,enabled=true),api){_,_->"fixture"}
        val sync=SharedPlotSync({store.writableDatabase},notices=store.plotThresholdNotices){generatePlotPair(model,it)}
        val repo=CreativeRepository(store,model,copy,synopsis=sync)
        val db get()=store.writableDatabase
        var thread:String?=null
        suspend fun addTurn(text:String) {
            val start=store.startReply(copy.id,thread,"下一步",false,emptyList(),null,false)
            thread=start.threadId
            store.finishReply(copy.id,start,text,true,emptySet(),null,true)
        }
        suspend fun assertSaved(local:String,full:String,done:Int) {
            assertEquals(local,store.storyChapters(copy.id).first().overview)
            assertEquals(full,store.plotState(copy.id).total)
            assertEquals(done,store.plotCoverage(copy.id).done)
        }
        fun input(index:Int)=JSONObject(sent[index].getJSONArray("messages").getJSONObject(1).getString("content"))
        override fun close()=store.close()
    }
    @Test fun oldLiteralEscapeIsDecodedOnReadAndOnNextRequestThenCompleteOversizeChapterIsSaved() {
        Fixture().use { f ->
            val oldLocal="船靠岸。\\n港口有灯。"
            val oldFull="开端。\\n旧港。"
            runBlocking {
                f.addTurn("到了旧港。");assertTrue(f.sync.sync(f.copy.id,manual=true).also{ok->if(!ok)fail("sync failed: "+f.store.plotCoverage(f.copy.id)+" "+f.store.plotState(f.copy.id)+" active="+f.store.plotCopy()+" owner="+f.copy.id+" calls="+f.sent.size)})
                // Only our synthetic test row: mimic an old successful result saved with a literal slash.
                f.db.execSQL("UPDATE plot_step SET local_text=?,total=? WHERE copy_id=?",arrayOf(oldLocal,oldFull,f.copy.id))
                f.db.execSQL("UPDATE creative_story_memory SET overview=? WHERE thread_id=?",arrayOf(oldLocal,f.thread!!))
                f.assertSaved("船靠岸。\n港口有灯。","开端。\n旧港。",1)
                assertEquals("开端。\n旧港。",f.repo.plotText())
                f.addTurn("继续在港口探索。")
            }
            val complete="首句。"+ "一".repeat(795)+"末句。"
            f.content="【本段概要】\\n$complete\\n\\n另一段。\\n【全文概要】\\n旧港仍有灯。"
            ui.setContent { WriteTheme { CreativeStoryLibraryDialog(f.repo,rememberCoroutineScope(),initialTab=1){};PlotThresholdDialog(f.store.plotThresholdNotices) } }
            fun waitFor(text:String){ui.waitUntil(12000){ui.onAllNodesWithText(text,substring=true).fetchSemanticsNodes().isNotEmpty()}}
            waitFor("1 / 2");ui.onNodeWithText("更新剧情概要").performClick();waitFor("概要容量提醒");ui.onNodeWithTag("creative.plot.threshold.notice").assertTextContains("本次概要已完整保存",substring=true);proof("overview-crossing-proof.png");ui.onNodeWithText("知道了").performClick();waitFor("已整理 2 / 2")
            val expected="$complete\n\n另一段。"
            runBlocking {
                f.assertSaved(expected,"旧港仍有灯。",2)
                assertTrue(f.store.storyChapters(f.copy.id).first().overviewCurrent)
            }
            val input=f.input(1);assertEquals("船靠岸。\n港口有灯。",input.getString("priorLocal"));assertEquals("开端。\n旧港。",input.getString("priorFull"))
            assertEquals(f.sent[0].getJSONArray("messages").getJSONObject(0).toString(),f.sent[1].getJSONArray("messages").getJSONObject(0).toString())
            assertEquals(1800,f.sent[1].getInt("max_tokens"))
            ui.onNodeWithText("章节概要").performClick()
            waitFor("已超过阈值")
            ui.onNodeWithTag("creative.plot.chapter.usage",useUnmergedTree=true).assertExists()
                .assertTextContains(plotSummaryUsed(expected).toString()+" / "+CHAPTER_TOKENS,substring=true)
        }
    }
    @Test fun lengthReasonReceptionOverflowAndFullViolationNeverAdvanceTheCheckpoint()=runBlocking {
        Fixture().use { f ->
            f.addTurn("完成第一轮。");assertTrue(f.sync.sync(f.copy.id,manual=true).also{ok->if(!ok)fail("sync failed: "+f.store.plotCoverage(f.copy.id)+" "+f.store.plotState(f.copy.id)+" active="+f.store.plotCopy()+" owner="+f.copy.id+" calls="+f.sent.size)})
            f.addTurn("已经发生的下一轮。")
            for((reason,body,issue) in listOf(
                Triple("length","【本段概要】看起来完整。\n【全文概要】看起来完整。",PlotIssue.MODEL_LENGTH),
                Triple("stop","字".repeat(16_000),PlotIssue.RECEIVE_LENGTH),
                Triple("stop","【本段概要】正常。\n【全文概要】"+"字".repeat(850),PlotIssue.FULL_LENGTH),
                Triple("stop","【本段概要】缺少全文。",PlotIssue.FORMAT)
            )) {
                f.finish=reason;f.content=body
                assertFalse(f.sync.sync(f.copy.id,manual=true))
                assertEquals(issue,f.store.plotCoverage(f.copy.id).issue)
                f.assertSaved("船靠岸。","船到达旧港。",1)
            }
            f.finish="stop";f.content="【本段概要】完整局部。\n【全文概要】完整全文。"
            assertTrue(f.sync.sync(f.copy.id,manual=true).also{ok->if(!ok)fail("sync failed: "+f.store.plotCoverage(f.copy.id)+" "+f.store.plotState(f.copy.id)+" active="+f.store.plotCopy()+" owner="+f.copy.id+" calls="+f.sent.size)});f.assertSaved("完整局部。","完整全文。",2)
            assertEquals(6,f.sent.size)
        }
    }
    @Test fun turningOffKeepsSavedViewsButOmitsEveryGeneratedOverviewFromActualMainline()=runBlocking {
        Fixture().use { f ->
            f.addTurn("可继续使用的原始对话。")
            f.content="【本段概要】前章标记不应发送。\n【全文概要】全文标记不应发送。"
            assertTrue(f.sync.sync(f.copy.id,manual=true).also{ok->if(!ok)fail("sync failed: "+f.store.plotCoverage(f.copy.id)+" "+f.store.plotState(f.copy.id)+" active="+f.store.plotCopy()+" owner="+f.copy.id+" calls="+f.sent.size)})
            val history=f.repo.history(f.thread!!)
            f.store.saveCheckpoint(f.copy.id,f.thread!!,CreativeCheckpoint("早期概要标记不应发送。",requireNotNull(history.last().id)))
            assertTrue(f.store.mainlineContextForModel(f.db,f.copy.id).contains("全文标记"))
            val role=f.store.saveCharacter(f.copy.id,null,"测试角色","喜欢图书")!!.id
            val contact=ContactDatabase(f.store)
            val key=ContactKey(f.copy.id,role)
            assertTrue(privateMessages(contact.prepare(key,"test-on"),"你好").any{it.text.contains("全文标记")})
            assertTrue(requireNotNull(WorldDatabase(f.store).read().active).mainline.contains("全文标记"))
            f.repo.setAutoOverview(false)
            val beforeDisabled=f.sent.size
            f.sync.sync(f.copy.id,manual=true)
            assertEquals(beforeDisabled,f.sent.size)
            assertTrue(f.repo.plotText().contains("全文标记"))
            assertEquals("",f.store.mainlineContextForModel(f.db,f.copy.id))
            assertFalse(privateMessages(contact.prepare(key,"test-off"),"你好").any{it.text.contains("全文标记")})
            assertTrue(requireNotNull(WorldDatabase(f.store).read().active).mainline.isEmpty())
            val longSource=f.repo.continuationSource(f.thread,"")
            assertFalse(longSource.facts.contains("标记不应发送"))
            assertTrue(longSource.facts.contains("可继续使用的原始对话"))
            f.creativeContent="继续走。"
            val before=f.sent.size
            f.repo.ask("继续",f.thread,null,keepDraft=true).collect{}
            assertEquals(before+1,f.sent.size)
            val request=f.sent.last().getJSONArray("messages").toString()
            assertFalse(request.contains("标记不应发送"));assertTrue(request.contains("可继续使用的原始对话"))
            assertTrue(f.repo.plotText().contains("全文标记"))
        }
    }

    @Test fun globalClearButtonPreservesBothCopiesAndNextMainlineHasNoOverview() {
        Fixture().use { f ->
            val other=runBlocking {
                f.addTurn("旧原始剧情仍保留。")
                f.content="【本段概要】被清空的第一章。\n【全文概要】被清空的第一份全文。"
                assertTrue(f.sync.sync(f.copy.id,manual=true).also{ok->if(!ok)fail("sync failed: "+f.store.plotCoverage(f.copy.id)+" "+f.store.plotState(f.copy.id)+" active="+f.store.plotCopy()+" owner="+f.copy.id+" calls="+f.sent.size)})
                val other=f.store.createAndSelect("第二个副本",true)
                f.store.setAutoOverview(other,true)
                val start=f.store.startReply(other,null,"另一份输入",false,emptyList(),null,false)
                f.store.finishReply(other,start,"另一份原始正文。",true,emptySet(),null,true)
                f.content="【本段概要】被清空的第二章。\n【全文概要】被清空的第二份全文。"
                assertTrue(f.sync.sync(other,manual=true));f.store.select(f.copy.id)
                other to start.threadId
            }
            ui.setContent { WriteTheme { CreativeStoryLibraryDialog(f.repo,rememberCoroutineScope(),initialTab=1){} } }
            fun waitFor(text:String){ui.waitUntil(12000){ui.onAllNodesWithText(text,substring=true).fetchSemanticsNodes().isNotEmpty()}}
            waitFor("被清空的第一份全文")
            ui.onNodeWithTag("creative.plot.clear").performClick();waitFor("清空所有概要？")
            ui.onNodeWithText("取消").performClick();waitFor("被清空的第一份全文")
            ui.onNodeWithTag("creative.plot.clear").performClick()
            ui.onNodeWithText("清空所有概要").performClick();waitFor("已整理 0 / 0")
            ui.onAllNodesWithText("被清空的第一份全文",substring=true).assertCountEquals(0)
            proof("overview-cleared-proof.png")
            ui.onNodeWithText("章节概要").performClick();waitFor("暂无完整正文")
            ui.onAllNodesWithText("被清空的第一章",substring=true).assertCountEquals(0)
            runBlocking {
                assertEquals("",f.repo.plotText());assertEquals("",f.store.plotText(other.first))
                assertEquals("",f.store.storyChapters(other.first).first().overview)
                assertTrue(f.repo.history(f.thread!!).any{it.text=="旧原始剧情仍保留。"})
                assertTrue(f.store.history(other.first,other.second).any{it.text=="另一份原始正文。"})
                assertTrue(f.store.autoOverview(other.first));assertTrue(f.repo.autoOverview())
                val boundary=f.store.overviewReset()
                assertTrue(boundary.plotFloor>0);assertTrue(boundary.messageFloor>0)
                val before=f.sent.size
                assertTrue(f.sync.sync(f.copy.id,manual=true).also{ok->if(!ok)fail("sync failed: "+f.store.plotCoverage(f.copy.id)+" "+f.store.plotState(f.copy.id)+" active="+f.store.plotCopy()+" owner="+f.copy.id+" calls="+f.sent.size)});assertEquals(before,f.sent.size)
                f.creativeContent="首次清空后的新正文。"
                f.content="【本段概要】新的剧情概要。\n【全文概要】新的全文概要。"
                f.repo.ask("继续新的一轮",f.thread,null,keepDraft=true).collect{}
                assertTrue(f.sync.sync(f.copy.id,manual=true).also{ok->if(!ok)fail("sync failed: "+f.store.plotCoverage(f.copy.id)+" "+f.store.plotState(f.copy.id)+" active="+f.store.plotCopy()+" owner="+f.copy.id+" calls="+f.sent.size)})
                val next=f.sent.drop(before)
                assertTrue(next.isNotEmpty())
                assertTrue(next[0].getBoolean("stream"))
                File(base.cacheDir,"overview-next-synthetic-request.json").writeText(next[0].toString(2))
                assertFalse(next[0].toString().contains("被清空的"))
                assertTrue(next[0].toString().contains("旧原始剧情仍保留"))
                val summaryInputs=next.filterNot{it.getBoolean("stream")}
                assertTrue(summaryInputs.isNotEmpty())
                val data=JSONObject(summaryInputs.first().getJSONArray("messages").getJSONObject(1).getString("content"))
                assertEquals("",data.getString("priorLocal"));assertEquals("",data.getString("priorFull"))
                assertFalse(data.toString().contains("旧原始剧情仍保留"));assertTrue(data.toString().contains("首次清空后的新正文"))
                f.assertSaved("新的剧情概要。","新的全文概要。",1)
            }
        }
    }

    @Test fun clearingWhileOverviewIsInFlightRejectsOldResultsAndPreservesRawTurns()=runBlocking {
        Fixture().use { f ->
            f.addTurn("旧原始第一轮。");assertTrue(f.sync.sync(f.copy.id,manual=true))
            f.addTurn("旧原始第二轮。")
            val before=f.store.overviewReset()
            val latest=requireNotNull(f.store.storyChapters(f.copy.id).first().latest)
            val ready=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
            val worker=SharedPlotSync({f.db}) {
                ready.complete(Unit);release.await();PlotPair("迟到的章概要","迟到的全文概要")
            }
            val inflight=async { worker.sync(f.copy.id,manual=true) }
            ready.await();f.store.clearAllOverviews();release.complete(Unit);assertFalse(inflight.await())
            assertEquals("",f.repo.plotText())
            assertFalse(f.store.saveStoryOverview(f.copy.id,f.thread!!,latest,latest,"迟到的旧章概要",before.version))
            f.store.saveCheckpoint(f.copy.id,f.thread!!,CreativeCheckpoint("迟到的早期概要",latest),before.version)
            assertEquals("",f.store.checkpoint(f.copy.id,f.thread!!).text)
            assertEquals(0,f.store.plotCoverage(f.copy.id).total)
            assertTrue(f.repo.history(f.thread!!).any{it.text=="旧原始第二轮。"})
        }
    }
    @Test fun migrationThirtyToThirtyOneOnlyAddsResetBoundary() {
        Fixture().use { f ->
            SQLiteDatabase.create(null).use { old ->
                old.execSQL("CREATE TABLE copies(id TEXT,auto_overview INTEGER,recall INTEGER,state_enabled INTEGER)")
                old.execSQL("INSERT INTO copies VALUES('keep',1,1,1)")
                f.store.onUpgrade(old,30,31)
                assertEquals(OverviewReset(),old.overviewReset())
                assertEquals(listOf(1,1,1),old.queryList("SELECT auto_overview,recall,state_enabled FROM copies"){listOf(getInt(0),getInt(1),getInt(2))}.single())
            }
        }
    }

}
