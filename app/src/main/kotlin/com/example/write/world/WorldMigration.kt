package com.example.write.world

import android.database.sqlite.SQLiteDatabase
import com.example.ourworld.feature.ai.queryList
import com.example.ourworld.feature.ai.values
import org.json.JSONArray
import org.json.JSONObject

internal fun createConversationTables(db: SQLiteDatabase) {
    db.execSQL("""CREATE TABLE scene_conversations(
        copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE,
        id TEXT NOT NULL, place TEXT NOT NULL, title TEXT NOT NULL,
        role_ids TEXT, created_tick INTEGER NOT NULL,
        PRIMARY KEY(copy_id,id)
    )""")
    db.execSQL("ALTER TABLE scene_settings ADD COLUMN selected_conversations TEXT NOT NULL DEFAULT '{}'")
    db.execSQL("ALTER TABLE scene_events ADD COLUMN conversation_id TEXT")
    db.execSQL("ALTER TABLE scene_events ADD COLUMN rewound INTEGER NOT NULL DEFAULT 0")
}

internal fun SQLiteDatabase.writeConversation(copyId: String, session: WorldConversation) {
    val key = arrayOf(copyId, session.id)
    val data = values("copy_id" to copyId, "id" to session.id, "place" to session.place, "title" to session.name,
        "role_ids" to session.roleIds?.let { JSONArray(it).toString() }, "created_tick" to session.createdTick)
    if (update("scene_conversations", data, "copy_id=? AND id=?", key) == 0) {
        insertOrThrow("scene_conversations", null, data)
    }
}

private val oldDefaults = listOf(WorldPresets.main, "学校", "宿舍楼", "超市")

internal fun migratedPlaces(places: List<String>, current: String, casts: Set<String>, seen: Set<String>): List<String> {
    // Only drop untouched stock entries. Custom lists or even one visit/roster in the
    // old stock list count as evidence of use. Never discard a user-authored scene.
    val untouched = places == oldDefaults && current == WorldPresets.main &&
        (seen + casts).none { it != WorldPresets.main }
    return if (untouched) listOf(WorldPresets.main) else places
}

internal fun migrateWorldConversations(db: SQLiteDatabase) {
    createConversationTables(db)
    data class Prior(val copyId: String, val places: List<String>, val current: String, val castPlaces: Set<String>)
    val worlds = db.queryList("SELECT copy_id,places,place,casts FROM scene_settings") {
        Prior(getString(0), JSONArray(getString(1)).strings(), getString(2), decodeCasts(getString(3)).keys)
    }
    for (world in worlds) {
        val key = arrayOf(world.copyId)
        val seen = db.queryList("SELECT DISTINCT place FROM scene_events WHERE copy_id=?", key) { getString(0) }.toSet()
        val scenes = migratedPlaces(world.places, world.current, world.castPlaces, seen)
        for (place in scenes) {
            val session = defaultConversation(place)
            db.writeConversation(world.copyId, session)
            db.update("scene_events", values("conversation_id" to session.id),
                "copy_id=? AND place=? AND turn IS NOT NULL", arrayOf(world.copyId, place))
        }
        db.update("scene_settings", values("places" to JSONArray(scenes).toString(),
            "selected_conversations" to JSONObject().put(world.current, sceneDefaultId(world.current)).toString()),
            "copy_id=?", key)
    }
}

/**
 * v30: retire only unequivocally untouched auto-generated "main" placeholder.
 * Old records lack creation provenance; any explicit selection, roster, custom title,
 * visit/rewind, scene memory, note, or adjacent persisted plot evidence keeps the scene.
 * No user messages, chapters, drafts or copy settings are erased.
 */
internal fun removeUnusedDefaultWorldScenes(db: SQLiteDatabase) {
    val main = WorldPresets.main
    val legacyId = sceneDefaultId(main)
    data class Candidate(val copy: String, val places: List<String>, val current: String)
    val candidates = db.queryList("""SELECT copy_id,places,place,casts,selected_conversations,goal,notes
        FROM scene_settings""") {
        val configured = JSONArray(getString(1)).strings()
        val casts = decodeCasts(getString(3))
        val selected = JSONObject(getString(4))
        if (main !in configured || main in casts || selected.has(main) ||
            getString(5).isNotBlank() || getString(6).isNotBlank()) null
        else Candidate(getString(0),configured,getString(2))
    }.filterNotNull()
    for ((copy, places, current) in candidates) {
        val key = arrayOf(copy,main)
        val sessions = db.queryList("""SELECT id,title,role_ids,created_tick,memory_cycle
            FROM scene_conversations WHERE copy_id=? AND place=?""", key) {
            getString(0) == legacyId && getString(1) == "会话 1" &&
                isNull(2) && getLong(3) == 0L && getLong(4) == 0L
        }
        if (sessions.singleOrNull() != true) continue
        val events = db.queryList("SELECT 1 FROM scene_events WHERE copy_id=? AND place=? LIMIT 1", key) { 1 }
        val plot = db.queryList("SELECT 1 FROM plot_turn WHERE copy_id=? AND kind=1 AND scope=? LIMIT 1",
            arrayOf(copy,legacyId)) { 1 }
        if (events.isNotEmpty() || plot.isNotEmpty()) continue
        val kept = places.filterNot { it == main }
        check(db.delete("scene_conversations", "copy_id=? AND place=? AND id=?", key + legacyId) == 1)
        check(db.update("scene_settings",values("places" to JSONArray(kept).toString(),
            "place" to if (current == main) kept.firstOrNull().orEmpty() else current),
            "copy_id=?",arrayOf(copy)) == 1)
    }
}

/** Materialize former virtual initial sessions once; post-migration there is no fallback in storage. */
internal fun prepareWorldHardDeletion(db: SQLiteDatabase) {
    db.execSQL("ALTER TABLE scene_settings ADD COLUMN event_high_water INTEGER NOT NULL DEFAULT 0")
    db.execSQL("""UPDATE scene_settings SET event_high_water=COALESCE(
        (SELECT MAX(e.tick) FROM scene_events e WHERE e.copy_id=scene_settings.copy_id),0)""")
    val configured = db.queryList("SELECT copy_id,places FROM scene_settings") {
        getString(0) to JSONArray(getString(1)).strings()
    }
    for ((copy, places) in configured) {
        val present = db.queryList("SELECT DISTINCT place FROM scene_conversations WHERE copy_id=?", arrayOf(copy)) {
            getString(0)
        }.toHashSet()
        for (place in places) if (place !in present) db.writeConversation(copy, defaultConversation(place))
    }
}
