package com.example.write.novel

import android.database.sqlite.SQLiteDatabase
import com.example.ourworld.feature.ai.values
import org.json.JSONObject

private const val CREATIVE = 0
private const val SCENE = 1

internal fun createNovelTables(db: SQLiteDatabase) {
    db.execSQL("""CREATE TABLE novel_material_order(
        seq INTEGER PRIMARY KEY AUTOINCREMENT,
        copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE,
        source INTEGER NOT NULL, origin_id TEXT NOT NULL,
        part INTEGER NOT NULL, event_tick INTEGER, legacy INTEGER NOT NULL,
        UNIQUE(copy_id,source,origin_id,part)
    )""")
    db.execSQL("CREATE INDEX novel_material_copy_order ON novel_material_order(copy_id,seq)")
    db.execSQL("""CREATE TABLE novel_chapters(
        id TEXT PRIMARY KEY, copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE,
        title TEXT NOT NULL, body TEXT NOT NULL, after_seq INTEGER NOT NULL, through_seq INTEGER NOT NULL,
        source_token TEXT NOT NULL, sources TEXT NOT NULL,
        UNIQUE(copy_id,after_seq), UNIQUE(copy_id,through_seq)
    )""")
}

internal fun SQLiteDatabase.recordCreativeNovelTurn(copyId: String, inputId: Long, replyId: Long) {
    // Reserve both adjacent positions only on a successfully committed creative turn.
    // Reserving a user position while its reply streams could place it before an already accepted cutoff.
    for (id in listOf(inputId, replyId)) insertOrThrow("novel_material_order", null,
        values("copy_id" to copyId, "source" to CREATIVE, "origin_id" to id.toString(), "part" to 0, "legacy" to 0))
}

internal fun SQLiteDatabase.recordSceneNovelTurn(
    copyId: String, tick: Long, turnId: String, userText: String, replies: Int, legacy: Boolean = false,
) {
    for (part in (if (userText.isEmpty()) 1 else 0)..replies) {
        insertOrThrow("novel_material_order", null,
            values("copy_id" to copyId, "source" to SCENE, "origin_id" to turnId, "part" to part,
                "event_tick" to tick, "legacy" to if (legacy) 1 else 0))
    }
}

internal fun migrateNovelMaterials(db: SQLiteDatabase) {
    createNovelTables(db)
    // These old tables do not have comparable per-message timestamps: preserve each
    // source's original ordering without inferring chronology from mutable thread time.
    db.execSQL("""INSERT INTO novel_material_order(copy_id,source,origin_id,part,legacy)
        SELECT t.copy_id,0,CAST(m.id AS TEXT),0,1
        FROM messages m JOIN threads t ON t.id=m.thread_id
        WHERE m.role IN ('user','assistant') AND m.complete=1 AND
        CASE WHEN m.role='user' THEN (
            SELECT a.role='assistant' AND a.complete=1 FROM messages a
            WHERE a.thread_id=m.thread_id AND a.id>m.id ORDER BY a.id LIMIT 1
        ) ELSE (
            SELECT q.role='user' AND q.complete=1 FROM messages q
            WHERE q.thread_id=m.thread_id AND q.id<m.id ORDER BY q.id DESC LIMIT 1
        ) END AND NOT EXISTS(
            SELECT 1 FROM creative_state_turns s WHERE s.problem IS NOT NULL AND (s.input_id=m.id OR s.reply_id=m.id)
        ) ORDER BY m.id""")
    db.rawQuery("""SELECT copy_id,tick,turn FROM scene_events
        WHERE turn IS NOT NULL AND rewound=0 ORDER BY rowid""", null).use { cursor ->
        while (cursor.moveToNext()) {
            val turn = JSONObject(cursor.getString(2))
            db.recordSceneNovelTurn(cursor.getString(0), cursor.getLong(1), turn.getString("id"),
                turn.getString("words"), turn.getJSONArray("replies").length(), legacy = true)
        }
    }
}
