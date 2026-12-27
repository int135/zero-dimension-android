package com.example.write.world

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.ourworld.feature.ai.queryList
import com.example.ourworld.feature.ai.values
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorldNoDefaultSceneSqlTest {
    @Test fun migrationDropsOnlyUnambiguousUnusedLegacyPlaceholder() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE copies(id TEXT PRIMARY KEY)")
            createWorldTables(db)
            createConversationTables(db)
            db.execSQL("ALTER TABLE scene_conversations ADD COLUMN memory_cycle INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE scene_settings ADD COLUMN event_high_water INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE TABLE plot_turn(copy_id TEXT,kind INTEGER,scope TEXT)")
            val main=WorldPresets.main
            val def=defaultConversation(main)
            fun seed(copy:String, session:WorldConversation=def, other:Boolean=false, casts:String="{}", selection:String="{}",notes:String="") {
                db.execSQL("INSERT INTO copies VALUES(?)",arrayOf(copy))
                db.insertOrThrow("scene_settings",null,values("copy_id" to copy,"place" to main,
                    "places" to JSONArray(if(other) listOf(main,"港口") else listOf(main)).toString(),
                    "goal" to "", "casts" to casts, "notes" to notes, "selected_conversations" to selection, "event_high_water" to 8L))
                db.writeConversation(copy,session)
                db.update("scene_conversations",values("memory_cycle" to session.memoryCycle),"copy_id=?",arrayOf(copy))
                if(other) db.writeConversation(copy,WorldConversation("dock","港口","港口对话",emptyList(),1))
            }
            seed("untouched")
            seed("otherRoom",other=true)
            seed("sameName",session=def.copy(id="user-generated-id"))
            seed("renamed",session=def.copy(name="自己命名"))
            seed("roster", casts="""{"主线":["actor"]}""")
            seed("selected", selection="""{"主线":"default:主线"}""")
            seed("memory",session=def.copy(memoryCycle=1))
            seed("noted",notes="已写共同笔记")
            seed("visited")
            db.insertOrThrow("scene_events",null,values("copy_id" to "visited","tick" to 1L,"place" to main,
                "clock_label" to "", "witnesses" to "[]", "turn" to null))
            seed("rewound")
            db.insertOrThrow("scene_events",null,values("copy_id" to "rewound","tick" to 2L,"place" to main,
                "clock_label" to "", "witnesses" to "[]", "turn" to null,"conversation_id" to def.id,"rewound" to 1))
            seed("plot")
            db.execSQL("INSERT INTO plot_turn VALUES('plot',1,?)",arrayOf(def.id))
            db.beginTransaction()
            try { removeUnusedDefaultWorldScenes(db); db.setTransactionSuccessful() } finally { db.endTransaction() }
            removeUnusedDefaultWorldScenes(db) // idempotent
            fun places(copy:String)=db.queryList("SELECT places,place,event_high_water FROM scene_settings WHERE copy_id=?",arrayOf(copy)) {
                Triple(JSONArray(getString(0)).strings(),getString(1),getLong(2))
            }.single()
            assertEquals(Triple(emptyList<String>(),"",8L),places("untouched"))
            assertEquals(Triple(listOf("港口"),"港口",8L),places("otherRoom"))
            val kept=listOf("sameName","renamed","roster","selected","memory","noted","visited","rewound","plot")
            for(copy in kept) assertEquals(listOf(main),places(copy).first)
            assertEquals(9,db.queryList("SELECT copy_id FROM scene_conversations WHERE place=?",arrayOf(main)){getString(0)}.size)
            assertEquals("港口对话",db.queryList("SELECT title FROM scene_conversations WHERE copy_id='otherRoom'"){getString(0)}.single())
            assertEquals(2,db.queryList("SELECT tick FROM scene_events"){getLong(0)}.size)
        }
    }
}
