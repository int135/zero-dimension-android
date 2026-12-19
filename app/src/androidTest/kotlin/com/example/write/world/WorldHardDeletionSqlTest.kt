package com.example.write.world

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.ourworld.feature.ai.queryList
import com.example.ourworld.feature.ai.values
import com.example.write.novel.createNovelTables
import com.example.write.novel.recordSceneNovelTurn
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** In-memory synthetic data only; production helper, SQLite tables and transaction behavior. */
@RunWith(AndroidJUnit4::class)
class WorldHardDeletionSqlTest {
    @Test fun hardDeletesOnlyOwnSourceRowsBeforeIndexNeitherResurrectsNorTouchesAcceptedChapter() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE copies(id TEXT PRIMARY KEY)")
            db.execSQL("INSERT INTO copies VALUES ('copy'),('other')")
            createWorldTables(db)
            createConversationTables(db)
            createNovelTables(db)
            for (copy in listOf("copy", "other")) {
                db.insertOrThrow("scene_settings", null, values("copy_id" to copy, "goal" to "",
                    "places" to """["主线","操场","教室"]""", "place" to "操场", "notes" to "已主动共享", "casts" to "{}"))
                db.writeConversation(copy, WorldConversation("second", "操场", "同场兄弟会话", null, 0))
                db.writeConversation(copy, defaultConversation("操场"))
            }
            fun event(copy: String, id: String, tick: Long, place: String, chat: String?, rewound: Boolean = false, visit: Boolean = false) {
                db.insertOrThrow("scene_events", null, values("copy_id" to copy, "tick" to tick, "place" to place,
                    "clock_label" to "往事", "witnesses" to """["a"]""", "conversation_id" to chat,
                    "turn" to if (rewound || visit) null else id, "rewound" to if (rewound) 1 else 0))
                if (!visit) db.recordSceneNovelTurn(copy, tick, id, "虚构对话", 1)
            }
            event("copy", "retained", 1, "教室", sceneDefaultId("教室"))
            event("copy", "visit", 2, "操场", null, visit = true)
            event("copy", "sibling", 3, "操场", "second")
            event("copy", "legacy-null", 4, "操场", null)
            event("copy", "rewound", 5, "操场", sceneDefaultId("操场"), rewound = true)
            event("other", "other", 5, "操场", sceneDefaultId("操场"))
            db.execSQL("INSERT INTO novel_material_order(copy_id,source,origin_id,part,event_tick,legacy) VALUES ('copy',0,'creative1',0,5,0)")
            db.execSQL("""INSERT INTO novel_chapters VALUES ('accepted','copy','既有章节','独立正文',0,19,'s','[]')""")

            prepareWorldHardDeletion(db)
            assertEquals(5L, db.queryList("SELECT event_high_water FROM scene_settings WHERE copy_id='copy'") { getLong(0) }.single())
            assertTrue(db.queryList("SELECT id FROM scene_conversations WHERE copy_id='copy'") { getString(0) }
                .contains(sceneDefaultId("教室")))

            db.beginTransaction()
            try {
                db.deleteWorldChildren("copy", emptySet(), listOf(defaultConversation("操场")))
            } finally { db.endTransaction() }
            assertEquals(5, db.queryList("SELECT tick FROM scene_events WHERE copy_id='copy'") { getLong(0) }.size)

            db.beginTransaction()
            try {
                db.deleteWorldChildren("copy", emptySet(), listOf(defaultConversation("操场")))
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            assertEquals(listOf(1L, 2L, 3L), db.queryList("SELECT tick FROM scene_events WHERE copy_id='copy' ORDER BY tick") { getLong(0) })
            assertEquals(listOf("creative1", "retained", "sibling"), db.queryList(
                "SELECT DISTINCT origin_id FROM novel_material_order WHERE copy_id='copy' ORDER BY origin_id") { getString(0) })
            assertEquals(listOf("second"), db.queryList("SELECT id FROM scene_conversations WHERE copy_id='copy' AND place='操场'") { getString(0) })

            db.beginTransaction()
            try {
                db.deleteWorldChildren("copy", setOf("操场"), emptyList())
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            assertEquals(listOf(1L), db.queryList("SELECT tick FROM scene_events WHERE copy_id='copy'") { getLong(0) })
            assertEquals(listOf(5L), db.queryList("SELECT tick FROM scene_events WHERE copy_id='other'") { getLong(0) })
            assertEquals(2, db.queryList("SELECT origin_id FROM novel_material_order WHERE copy_id='other'") { getString(0) }.size)
            assertEquals(listOf("creative1", "retained"), db.queryList(
                "SELECT DISTINCT origin_id FROM novel_material_order WHERE copy_id='copy' ORDER BY origin_id") { getString(0) })
            assertEquals("独立正文", db.queryList("SELECT body FROM novel_chapters WHERE id='accepted'") { getString(0) }.single())
            assertEquals("已主动共享" to 5L, db.queryList(
                "SELECT notes,event_high_water FROM scene_settings WHERE copy_id='copy'") { getString(0) to getLong(1) }.single())
        }
    }
}
