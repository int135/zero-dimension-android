package com.example.write.contacts

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.CreativeStore
import com.example.ourworld.feature.ai.queryList
import com.example.ourworld.feature.ai.values
import com.example.write.novel.createNovelTables
import com.example.write.novel.recordCreativeNovelTurn
import com.example.write.novel.recordSceneNovelTurn
import org.junit.Assert.*
import org.junit.Test

/** Synthetic v21 database held in memory; the installed user's database is never opened. */
class ContactSqlTest {
    private fun fixture(action: (SQLiteDatabase, ContactDatabase) -> Unit) {
        SQLiteDatabase.create(null).use { db ->
            db.setForeignKeyConstraintsEnabled(true)
            db.execSQL("CREATE TABLE copies(id TEXT PRIMARY KEY,name TEXT NOT NULL)")
            db.execSQL("CREATE TABLE creative_characters(id TEXT PRIMARY KEY, copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE, name TEXT NOT NULL,profile TEXT NOT NULL)")
            db.execSQL("CREATE TABLE threads(id TEXT PRIMARY KEY,copy_id TEXT NOT NULL)")
            db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY,thread_id TEXT,role TEXT,body TEXT,complete INTEGER)")
            db.execSQL("CREATE TABLE scene_events(copy_id TEXT NOT NULL,tick INTEGER,place TEXT,witnesses TEXT,turn TEXT,rewound INTEGER)")
            createNovelTables(db)
            db.execSQL("INSERT INTO copies VALUES ('earth','星球'),('moon','月球')")
            db.execSQL("INSERT INTO creative_characters VALUES ('star','earth','同名','画地图'),('cloud','earth','小云','爱喝茶'),('rock','moon','同名','写程序')")
            db.execSQL("INSERT INTO threads VALUES ('s','earth'),('t','moon')")
            db.execSQL("INSERT INTO messages VALUES (1,'s','user','修好地图',1),(2,'s','assistant','地图已经修好',1),(3,'t','user','绝密火山',1),(4,'t','assistant','异世界火山',1)")
            db.recordCreativeNovelTurn("earth",1,2)
            db.recordCreativeNovelTurn("moon",3,4)
            db.execSQL("INSERT INTO novel_chapters VALUES ('old','earth','旧章','保留旧稿',0,2,'initial','[]')")
            db.version = 21
            db.beginTransaction()
            try {
                CreativeStore.get(InstrumentationRegistry.getInstrumentation().targetContext).onUpgrade(db,21,22)
                db.version = 22
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            action(db, ContactDatabase({db}) { _,copy -> if (copy == "earth") "旧剧情概要" else "月球概要" })
        }
    }

    @Test fun v28MigrationAndAtomicWithdrawalRemoveOnlySelectedPrivatePairsAndSourceRows() = fixture { db, store ->
        // Synthetic old schema. No installed story/database or provider calls are used.
        db.execSQL("ALTER TABLE copies ADD COLUMN player_role TEXT NOT NULL DEFAULT ''")
        db.version = 28
        CreativeStore.get(InstrumentationRegistry.getInstrumentation().targetContext).onUpgrade(db,28,29)
        db.version = 29
        val a = ContactKey("earth","star")
        val b = ContactKey("earth","cloud")
        val c = ContactKey("moon","rock")
        fun insert(peer: ContactKey,id: String, text: String) {
            store.accept(peer,store.prepare(peer,id),ContactTurn(id,text,"reply-"+text))
        }
        insert(a,"same","unique-deleted")
        insert(a,"second","retained")
        insert(b,"same","other-character")
        insert(c,"same","other-copy")
        store.draft(a,"do-not-delete")
        val stale = store.prepare(a,"waiting")
        val before = db.contactExchanges("earth")
        assertEquals(3,before.size)
        try { store.delete(a,setOf("same","missing")); fail("invalid selection accepted") }
        catch(e: ApiError) { assertEquals(409,e.status) }
        assertEquals(2,store.chat(a).turns.size)
        val result=store.delete(a,setOf("same"))
        assertEquals(listOf("second"),result.turns.map { it.id })
        assertEquals("do-not-delete",result.draft)
        assertEquals(1L,db.contactDeletionRevision("earth"))
        assertEquals(0L,db.contactDeletionRevision("moon"))
        assertEquals(listOf("same"),store.chat(b).turns.map { it.id })
        assertEquals(listOf("same"),store.chat(c).turns.map { it.id })
        assertFalse(db.contactExchanges("earth").any { "unique-deleted" in it.me || "unique-deleted" in it.them })
        assertTrue(db.contactExchanges("earth",recipients=listOf("star")).all { it.me == "retained" })
        assertEquals(4,db.queryList("SELECT seq FROM novel_material_order WHERE source=2 AND copy_id='earth'") { getLong(0) }.size)
        assertEquals(2,db.queryList("SELECT seq FROM novel_material_order WHERE source=2 AND copy_id='moon'") { getLong(0) }.size)
        try { store.prepare(a,"same"); fail("withdrawal recreated by retry") }
        catch(e: ApiError) { assertEquals(409,e.status) }
        try { store.accept(a,stale,ContactTurn("waiting","old pending","stale reply")); fail("stale earlier-history snapshot accepted") }
        catch(e: ApiError) { assertEquals(409,e.status) }
        assertFalse(privateMessages(store.prepare(a,"new"),"next").any { it.text.contains("unique-deleted") })
        store.delete(a,setOf("second"))
        assertEquals(ContactChat(emptyList(),"do-not-delete"),store.chat(a))
        assertEquals(2L,db.contactDeletionRevision("earth"))
        assertEquals(4,db.queryList("SELECT id FROM messages") { getLong(0) }.size)
        assertEquals(listOf("保留旧稿"),db.queryList("SELECT body FROM novel_chapters") { getString(0) })
        assertTrue(db.queryList("PRAGMA foreign_key_check") { getString(0) }.isEmpty())
    }

    @Test fun withdrawalSurvivesDatabaseReopenAndInvalidatesOnlyContactDerivedContinuation() = kotlinx.coroutines.runBlocking {
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=java.io.File(base.cacheDir,"withdraw-fixture-"+java.util.UUID.randomUUID()).also { check(it.mkdir()) }
        val context=object : android.content.ContextWrapper(base) {
            override fun getNoBackupFilesDir()=dir
            override fun getApplicationContext(): android.content.Context=this
        }
        val ctor=CreativeStore::class.java.getDeclaredConstructor(android.content.Context::class.java).apply { isAccessible=true }
        var first: CreativeStore? = null
        var second: CreativeStore? = null
        try {
            val store=ctor.newInstance(context).also { first=it }
            val copy=store.copies().first().id
            val role=requireNotNull(store.saveCharacter(copy,null,"虚构角色","身份")).id
            val peer=ContactKey(copy,role)
            val db=ContactDatabase(store)
            db.accept(peer,db.prepare(peer,"old"),ContactTurn("old","仅测试的独特原话","仅测试的对应答复"))
            val saved=store.contactRevision(copy)
            val withMail=com.example.ourworld.feature.ai.StorySource(copy,null,null,0L,0L,
                "背景\n"+contactEvidence(store.writableDatabase.contactExchanges(copy),"独特原话",600),saved)
            assertTrue(withMail.usesContactEvidence)
            val withNoMail=withMail.copy(facts="无私聊的剧情")
            val old=com.example.ourworld.feature.ai.StoryDraft("",1000,source=withMail)
            val unrelated=com.example.ourworld.feature.ai.StoryDraft("",1000,source=withNoMail)
            store.saveOneLineDraft(copy,"with",old)
            store.saveOneLineDraft(copy,"without",unrelated)
            db.delete(peer,setOf("old"))
            try { store.saveOneLineDraft(copy,"with",old); fail("stale draft restored") }
            catch (_: com.example.ourworld.feature.ai.StoryIssue) {}
            store.saveOneLineDraft(copy,"without",unrelated)
            assertEquals(unrelated,store.oneLineDraft(copy,"without"))
            store.close(); first=null
            val reopened=ctor.newInstance(context).also { second=it }
            val fresh=ContactDatabase(reopened)
            assertEquals(ContactChat(emptyList(),""),fresh.chat(peer))
            assertTrue(reopened.writableDatabase.contactExchanges(copy).isEmpty())
            assertEquals(saved+1,reopened.contactRevision(copy))
            try { fresh.prepare(peer,"old"); fail("old ID resurrected") }
            catch(e: ApiError) { assertEquals(409,e.status) }
        } finally {
            first?.close(); second?.close()
            // Only this UUID-named fixture lives here.
            dir.deleteRecursively()
        }
    }

    @Test fun migrationCreatesEmptyDmsWithoutChangingExistingManuscriptsAndRestrictsMembership() = fixture { db, store ->
        assertEquals(22,db.version)
        assertEquals(listOf("保留旧稿"),db.queryList("SELECT body FROM novel_chapters") { getString(0) })
        assertEquals(4,db.queryList("SELECT body FROM messages") { getString(0) }.size)
        assertEquals(listOf("star","cloud"),store.characters("earth").map { it.id })
        assertEquals(ContactChat(emptyList(),""),store.chat(ContactKey("earth","star")))
        try { store.chat(ContactKey("earth","rock")); fail("cross-copy access") } catch (e: ApiError) { assertEquals(404,e.status) }
        try {
            db.execSQL("INSERT INTO contact_drafts VALUES ('earth','rock','不属于这个副本')")
            fail("foreign key not enforced")
        } catch (_: SQLiteConstraintException) {}
        assertTrue(db.queryList("PRAGMA foreign_key_check") { getString(0) }.isEmpty())
    }

    @Test fun completedTurnAndChronologyAreAtomicRenameStableAndCascadeScoped() = fixture { db, store ->
        val key = ContactKey("earth","star"); val different = ContactKey("moon","rock")
        store.draft(key,"你来做地图？"); store.draft(different,"我的草稿")
        val before = store.prepare(key,"req")
        val sent=ContactTurn("req","你来做地图？","明天给你地图！")
        store.accept(key,before,sent); store.accept(key,before,sent)
        assertEquals(ContactChat(listOf(sent),""),store.chat(key))
        assertEquals(listOf(0,1),db.queryList("SELECT part FROM novel_material_order WHERE source=2 ORDER BY seq") { getInt(0) })
        assertEquals(listOf("同名"),db.queryList("SELECT role_name FROM contact_turns") { getString(0) })
        db.execSQL("UPDATE creative_characters SET name='新名字' WHERE id='star'")
        assertEquals(listOf(sent),store.chat(key).turns)
        assertEquals("新名字",store.prepare(key,"another").identity.name)
        db.execSQL("DELETE FROM creative_characters WHERE copy_id='earth' AND id='star'")
        assertTrue(db.queryList("SELECT seq FROM novel_material_order WHERE source=2") { getLong(0) }.isEmpty())
        assertEquals(listOf("保留旧稿"),db.queryList("SELECT body FROM novel_chapters") { getString(0) })
        assertEquals("我的草稿",store.chat(different).draft)
    }

    @Test fun receivesCanonOnlyFromThisCopyAndScenesWitnessedByThisCharacter() = fixture { db, store ->
        val key = ContactKey("earth","star")
        fun scene(tick: Long, witness: String, words: String, rewound: Int) {
            val id="scene"+tick
            val body=org.json.JSONObject().put("id",id).put("words",words).put("replies",org.json.JSONArray()).toString()
            db.insertOrThrow("scene_events",null,values("copy_id" to "earth","tick" to tick,"place" to "小径",
                "witnesses" to org.json.JSONArray(listOf(witness)).toString(),"turn" to body,"rewound" to rewound))
            db.recordSceneNovelTurn("earth",tick,id,words,0)
        }
        scene(1,"star","看见了鲸鱼",0);scene(2,"cloud","云的秘密",0);scene(3,"star","已撤回的相遇",1)
        val other = ContactKey("earth","cloud")
        store.accept(other,store.prepare(other,"c"),ContactTurn("c","另一私聊原文","保密"))
        val ctx=store.prepare(key,"request")
        assertEquals("旧剧情概要", ctx.fullOverview)
        assertTrue(ctx.recentCanon.any { "地图已经修好" in it })
        assertTrue(ctx.recentCanon.any { "看见了鲸鱼" in it })
        for (hidden in listOf("绝密火山","云的秘密","已撤回的相遇","另一私聊原文","保密")) assertFalse(ctx.recentCanon.any { hidden in it })
        assertTrue(ctx.recent.isEmpty())
    }

    @Test fun sendRereadsCanonicalTotalWithoutBorrowingChaptersOrAnotherCopy() = fixture { db, _ ->
        // Add the production overview reader's tables to this synthetic in-memory fixture.
        db.execSQL("ALTER TABLE threads ADD COLUMN title TEXT DEFAULT '章'")
        db.execSQL("ALTER TABLE threads ADD COLUMN story_order INTEGER DEFAULT 0")
        db.execSQL("CREATE TABLE creative_story_memory(thread_id TEXT,through INTEGER,overview TEXT,total_key TEXT,total TEXT,failure TEXT DEFAULT '')")
        val realStore = CreativeStore.get(InstrumentationRegistry.getInstrumentation().targetContext)
        // The synthetic v22 fixture is intentionally a legacy chapter-chain reader.
        // Supply the current global reset metadata and explicitly opt this summary test in.
        com.example.ourworld.feature.ai.createOverviewReset(db)
        db.execSQL("ALTER TABLE copies ADD COLUMN auto_overview INTEGER NOT NULL DEFAULT 1")
        val sql = ContactDatabase({ db }, realStore::mainlineContextForModel)
        fun save(thread: String, through: Long, total: String) {
            val chapter = com.example.ourworld.feature.ai.StoryChapter(
                com.example.ourworld.feature.ai.AiThread(thread, "章"), through, through, "单章细节，不是全文", "", "", "", 1, 1, 0)
            db.insertOrThrow("creative_story_memory", null, values("thread_id" to thread, "through" to through,
                "overview" to chapter.overview, "total_key" to chapter.version(""), "total" to total))
        }
        val total = "序章标记。" + "临海小镇的传说。".repeat(90) + "结尾标记：灯已熄灭。"
        save("s", 2, total)
        save("t", 4, "另一副本的全文标记。")
        val prompts = mutableListOf<List<com.example.ourworld.core.data.LocalModelMessage>>()
        val repo = ContactRepository(sql) { prompts += listOf(it); "测试回信" }
        kotlinx.coroutines.runBlocking {
            repo.open("earth", "star")
            repo.saveDraft("earth", "star", "你好")
            assertTrue(prompts.isEmpty())
            repo.send("earth", "star", "你好", "a")
            val first = prompts.last().first().text
            assertTrue(total in first && "地图已经修好" in first)
            assertFalse("单章细节" in first || "另一副本的全文标记" in first)
            db.execSQL("UPDATE creative_story_memory SET total='剧情变化后重新保存的全文' WHERE thread_id='s'")
            repo.send("earth", "star", "后来呢", "b")
            assertTrue("剧情变化后重新保存的全文" in prompts.last().first().text)
            assertFalse("结尾标记" in prompts.last().first().text)
            assertEquals(listOf("你好", "测试回信", "后来呢"), prompts.last().drop(1).map { it.text })
            db.execSQL("UPDATE creative_story_memory SET total='' WHERE thread_id='s'")
            repo.send("earth", "star", "再见", "c")
            assertFalse("全文概要" in prompts.last().first().text || "单章细节" in prompts.last().first().text)
        }
    }

    @Test fun failedLedgerInsertOrChangedPersonaCannotLeaveHalfATurn() = fixture { db, store ->
        val key=ContactKey("earth","star")
        store.draft(key,"你好")
        val before=store.prepare(key,"stable")
        val turn=ContactTurn("stable","你好","嗨")
        db.execSQL("""CREATE TRIGGER simulated_disk_error BEFORE INSERT ON novel_material_order
            WHEN NEW.source=2 AND NEW.part=1 BEGIN SELECT RAISE(ABORT,'fixture'); END""")
        try { store.accept(key,before,turn); fail("write should fail") } catch (_: SQLiteConstraintException) {}
        assertEquals(ContactChat(emptyList(),"你好"),store.chat(key))
        assertTrue(db.queryList("SELECT seq FROM novel_material_order WHERE source=2") { getLong(0) }.isEmpty())
        db.execSQL("DROP TRIGGER simulated_disk_error")
        db.execSQL("UPDATE creative_characters SET profile='不同人设' WHERE id='star'")
        try { store.accept(key,before,turn); fail("stale in-flight reply") } catch (e: ApiError) { assertEquals(409,e.status) }
        store.accept(key,store.prepare(key,"stable"),turn)
        assertEquals(ContactChat(listOf(turn),""),store.chat(key))
    }
}
