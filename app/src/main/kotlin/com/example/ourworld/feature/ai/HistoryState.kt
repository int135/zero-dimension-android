package com.example.ourworld.feature.ai

import android.database.sqlite.SQLiteDatabase

// v32 historical extraction records remain readable and rollback-aware after the
// mainline switches to generated current-state snapshots. No legacy row is erased.
internal object HistoryState {
    fun create(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE creative_history_state_batch(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE
        )""")
        db.execSQL("""CREATE TABLE creative_history_state_checked(
            batch_id INTEGER NOT NULL REFERENCES creative_history_state_batch(id) ON DELETE CASCADE,
            reply_id INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
            owner_id TEXT NOT NULL,field_key TEXT NOT NULL,
            PRIMARY KEY(batch_id,reply_id,owner_id,field_key)
        )""")
        db.execSQL("CREATE INDEX history_state_checked_reply ON creative_history_state_checked(reply_id)")
        db.execSQL("""CREATE TABLE creative_history_state_dependency(
            batch_id INTEGER NOT NULL REFERENCES creative_history_state_batch(id) ON DELETE CASCADE,
            parent_id INTEGER NOT NULL REFERENCES creative_history_state_batch(id) ON DELETE CASCADE,
            PRIMARY KEY(batch_id,parent_id)
        )""")
        db.execSQL("ALTER TABLE creative_story_state ADD COLUMN history_batch INTEGER REFERENCES creative_history_state_batch(id) ON DELETE CASCADE")
        db.execSQL("ALTER TABLE creative_story_state ADD COLUMN history_anchor INTEGER")
        // Preserve legacy snapshots as authoritative through the source where they were saved.
        db.execSQL("""UPDATE creative_story_state SET history_anchor=COALESCE(reply_id,
            (SELECT MAX(m.id) FROM messages m WHERE m.thread_id=creative_story_state.thread_id
             AND m.role='assistant' AND m.complete=1))""")
    }

    /** Reuse the v32 dependency ledger for generated snapshots. These are
     * references to model input sources, not evidence or processed-field markers.
     * A later snapshot derived from an earlier deleted chapter must not continue
     * to override restored states. No raw prose is deleted by this ledger. */
    fun linkGenerated(db:SQLiteDatabase,copy:String,reply:Long,sourceReplies:Set<Long>):Long {
        val batch=db.insertOrThrow("creative_history_state_batch",null,values("copy_id" to copy))
        for(source in sourceReplies+reply) db.insertOrThrow("creative_history_state_checked",null,
            values("batch_id" to batch,"reply_id" to source,"owner_id" to "generated",
                "field_key" to "generated:source"))
        val parents=db.queryList("""SELECT DISTINCT history_batch,reply_id FROM creative_story_state
            WHERE copy_id=? AND history_batch IS NOT NULL AND reply_id IS NOT NULL""",arrayOf(copy)){
            getLong(0) to getLong(1)
        }.filter{it.second in sourceReplies}.map{it.first}.distinct()
        for(parent in parents) db.insertOrThrow("creative_history_state_dependency",null,
            values("batch_id" to batch,"parent_id" to parent))
        return batch
    }

    /** Invalidate the batch that depended on edited history and later derived batches.
     * Earlier independent checkpoints remain. Raw story and legacy/manual state are untouched. */
    fun invalidate(db:SQLiteDatabase,copy:String,thread:String,from:Long=0L) {
        val affected=db.queryList("""WITH RECURSIVE invalid(id) AS (
            SELECT DISTINCT c.batch_id FROM creative_history_state_checked c
            JOIN messages m ON m.id=c.reply_id
            JOIN creative_history_state_batch b ON b.id=c.batch_id
            WHERE b.copy_id=? AND m.thread_id=? AND m.id>=CAST(? AS INTEGER)
            UNION SELECT d.batch_id FROM creative_history_state_dependency d JOIN invalid i ON i.id=d.parent_id
            ) SELECT id FROM invalid""",arrayOf(copy,thread,from.toString())){getLong(0)}
        for(id in affected) db.delete("creative_history_state_batch","copy_id=? AND id=?",arrayOf(copy,id.toString()))
    }
}
