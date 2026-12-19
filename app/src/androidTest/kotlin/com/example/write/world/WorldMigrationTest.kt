package com.example.write.world

import android.database.sqlite.SQLiteDatabase
import com.example.ourworld.feature.ai.queryList
import com.example.ourworld.feature.ai.values
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WorldMigrationTest {
    @Test fun version18KeepsLegacyTurnBytesAndUnrelatedCreativeRows() {
        SQLiteDatabase.create(null).use { db ->
            db.setForeignKeyConstraintsEnabled(true)
            db.execSQL("CREATE TABLE copies(id TEXT PRIMARY KEY,name TEXT)")
            db.execSQL("CREATE TABLE one_line_drafts(copy_id TEXT PRIMARY KEY,payload TEXT)")
            db.execSQL("CREATE TABLE creative_characters(id TEXT PRIMARY KEY,copy_id TEXT,name TEXT,profile TEXT)")
            db.execSQL("CREATE TABLE messages(id TEXT PRIMARY KEY,body TEXT)")
            db.execSQL("INSERT INTO messages VALUES('m1','旧版创作文稿')")
            createWorldTables(db)
            val actors = listOf("a", "b")
            val legacyPlaces = listOf("主线", "自建地点")
            val turn = WorldTurn("立项", "自建地点", "来开发吧", listOf(WorldReply("甲", "立项通过", "a")),
                11L, "后天", actors)
            val raw = encodeTurn(turn)
            for (copy in listOf("copy1", "copy2")) {
                db.execSQL("INSERT INTO copies VALUES(?, '同名副本')", arrayOf(copy))
                db.execSQL("INSERT INTO one_line_drafts VALUES(?, '保留原稿')", arrayOf(copy))
                for (actor in actors) db.execSQL("INSERT INTO creative_characters VALUES(?,?,?, '原人设')",
                    arrayOf(actor + copy, copy, actor))
                val places = if (copy == "copy1") legacyPlaces else listOf("主线", "学校", "宿舍楼", "超市")
                db.insertOrThrow("scene_settings", null, values("copy_id" to copy, "goal" to "做游戏",
                    "places" to JSONArray(places).toString(), "place" to places.last().takeIf { copy == "copy1" }.orEmpty().ifBlank { "主线" },
                    "notes" to "公开笔记", "casts" to if (copy == "copy1") encodeCasts(mapOf(places.last() to actors)) else "{}"))
            }
            db.insertOrThrow("scene_events", null, values("copy_id" to "copy1", "tick" to 11L,
                "place" to turn.place, "clock_label" to turn.time, "witnesses" to JSONArray(actors).toString(),
                "turn" to raw))
            db.version = 17
            db.beginTransaction()
            try {
                migrateWorldConversations(db)
                db.version = 18
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            assertEquals(18, db.version)
            assertEquals(listOf("保留原稿", "保留原稿"), db.queryList("SELECT payload FROM one_line_drafts") { getString(0) })
            assertEquals(4, db.queryList("SELECT profile FROM creative_characters") { getString(0) }.size)
            assertEquals(listOf("旧版创作文稿"), db.queryList("SELECT body FROM messages") { getString(0) })
            val conversationId = sceneDefaultId(turn.place)
            assertEquals(listOf(raw to conversationId), db.queryList("SELECT turn,conversation_id FROM scene_events") {
                getString(0) to getString(1)
            })
            assertEquals(listOf(actors), db.queryList("SELECT witnesses FROM scene_events") { JSONArray(getString(0)).strings() })
            val selections = db.queryList(
                "SELECT place,selected_conversations FROM scene_settings WHERE copy_id='copy1'"
            ) { JSONObject(getString(1)).getString(getString(0)) }
            assertEquals(listOf(conversationId), selections)
            assertEquals(listOf("做游戏" to "公开笔记", "做游戏" to "公开笔记"),
                db.queryList("SELECT goal,notes FROM scene_settings ORDER BY copy_id") { getString(0) to getString(1) })
            assertEquals(listOf("主线"), db.queryList("SELECT place FROM scene_conversations WHERE copy_id='copy2'") { getString(0) })
            db.execSQL("DELETE FROM copies WHERE id='copy1'")
            assertEquals(listOf("copy2"), db.queryList("SELECT copy_id FROM scene_conversations") { getString(0) })
            assertTrue(db.queryList("PRAGMA foreign_key_check") { getString(0) }.isEmpty())
        }
    }
}
