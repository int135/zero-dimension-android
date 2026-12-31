package com.example.ourworld.feature.ai

import android.database.sqlite.SQLiteDatabase
import com.example.ourworld.feature.ai.state.StateBaseline
import com.example.ourworld.feature.ai.state.StatePlanGuard

internal data class GeneratedStateWork(val baseline:StateBaseline,val payload:String,val basis:String)
internal data class GeneratedStateAttempt(val id:String,val guard:StatePlanGuard,val changed:Int,val basis:String,
    val offstage: Set<String> = emptySet())

/** A durable staging anchor owned by one active creative request. The real
 * field deltas are written before prose, then attached to its complete reply
 * or discarded; an interrupted process cannot leave a fabricated chapter. */
internal object GeneratedState {
    fun create(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE creative_generated_state_attempts(
            id TEXT PRIMARY KEY,copy_id TEXT NOT NULL UNIQUE REFERENCES copies(id) ON DELETE CASCADE,
            thread_id TEXT REFERENCES threads(id) ON DELETE CASCADE,
            input_id INTEGER REFERENCES messages(id) ON DELETE CASCADE
        )""")
        db.execSQL("ALTER TABLE creative_story_state ADD COLUMN snapshot_attempt TEXT REFERENCES creative_generated_state_attempts(id) ON DELETE CASCADE")
        db.execSQL("CREATE INDEX creative_story_state_attempt ON creative_story_state(snapshot_attempt)")
    }
}
