package com.example.ourworld.feature.ai

import android.database.sqlite.SQLiteDatabase
import com.example.ourworld.feature.ai.state.StateBaseline
import com.example.ourworld.feature.ai.state.StateCommit
import com.example.ourworld.feature.ai.state.StateScope
import com.example.ourworld.feature.ai.state.StateSnapshot
import com.example.ourworld.feature.ai.state.StateWrite
import com.example.ourworld.feature.ai.state.putStateValue
import com.example.ourworld.feature.ai.state.stateValue
import org.json.JSONObject

// 动态状态按目录位置回放。只记录改过的字段，修改前章时不会被后章未改过的旧值覆盖。
internal object CreativeStoryState {
    fun create(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE creative_story_state(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE,
            thread_id TEXT REFERENCES threads(id) ON DELETE CASCADE,
            reply_id INTEGER REFERENCES messages(id) ON DELETE CASCADE,
            owner_id TEXT NOT NULL, changes TEXT NOT NULL
        )""")
        db.execSQL("CREATE INDEX creative_story_state_copy ON creative_story_state(copy_id,thread_id,id)")
    }

    fun seed(db: SQLiteDatabase, copy: String, thread: String?, state: StateBaseline) {
        // 旧快照只对应迁移时的章节断点。断点被撤回时让快照随原消息失效。
        val boundary = thread?.let {
            db.queryList("SELECT MAX(id) FROM messages WHERE thread_id=?", arrayOf(it)) {
                if (isNull(0)) null else getLong(0)
            }.single()
        }
        val writes = state.owners.map { StateWrite(it.copy(snapshot = StateSnapshot()), it.snapshot.json) }
        record(db, copy, thread, boundary, StateCommit(state.schema, writes))
    }

    fun record(db: SQLiteDatabase, copy: String, thread: String?, reply: Long?, commit: StateCommit, pending: Boolean = false,
        historyBatch:Long?=null,historyAnchor:Long?=null,snapshotAttempt:String?=null) {
        for ((owner, next) in commit.writes) {
            val before = JSONObject(owner.snapshot.json)
            val after = JSONObject(next)
            val changed = JSONObject()
            for (field in commit.schema.forScope(owner.scope)) {
                val oldValue = before.stateValue(field.path)
                val newValue = after.stateValue(field.path)
                if (oldValue?.toString() != newValue?.toString()) changed.put(field.id, newValue ?: JSONObject.NULL)
            }
            if (changed.length() > 0) db.insertOrThrow("creative_story_state", null, values(
                "copy_id" to copy, "thread_id" to thread, "reply_id" to reply, "owner_id" to owner.id,
                "changes" to changed.toString(),
            ).apply {
                if(pending) put("pending",1)
                if(historyBatch!=null) put("history_batch",historyBatch)
                if(historyAnchor!=null) put("history_anchor",historyAnchor)
                if(snapshotAttempt!=null) put("snapshot_attempt",snapshotAttempt)
            })
        }
    }

    fun read(db: SQLiteDatabase, copy: String, thread: String?, recall: Boolean, frame: StateBaseline): StateBaseline {
        val owners = frame.owners.associateBy { it.id }
        // 隐式的“当前状态”也有历史记录；不能只回放用户自定义的 fields。
        val byScope = StateScope.entries.associateWith { scope -> frame.schema.forScope(scope).associateBy { it.id } }
        val states = mutableMapOf<String, JSONObject>()
        val revisions = mutableMapOf<String, Long>()
        db.queryList(
            """SELECT s.id,s.owner_id,s.changes FROM creative_story_state s LEFT JOIN threads t ON t.id=s.thread_id
               WHERE s.copy_id=? AND (s.pending=0 OR ?='')
               AND (s.snapshot_attempt IS NULL OR (COALESCE(s.thread_id,'')=?))
               AND (s.thread_id IS NULL OR t.id=? OR (?='1' AND t.story_order<COALESCE(
                   (SELECT story_order FROM threads WHERE copy_id=s.copy_id AND id=?), 9223372036854775807)))
               ORDER BY s.pending,COALESCE(t.story_order,0),s.id""",
            arrayOf(copy, thread.orEmpty(),thread.orEmpty(), thread.orEmpty(), if (recall) "1" else "0", thread.orEmpty()),
        ) {
            val owner = owners[getString(1)] ?: return@queryList
            val state = states.getOrPut(owner.id) { JSONObject() }
            val fields = byScope.getValue(owner.scope)
            val changes = JSONObject(getString(2))
            for (id in changes.keys()) {
                val field = fields[id] ?: continue
                val value = changes.opt(id)?.takeUnless { it == JSONObject.NULL }
                if (value == null || field.kind.accepts(value)) state.putStateValue(field.path, value)
            }
            revisions[owner.id] = maxOf(getLong(0), revisions[owner.id] ?: 0L)
        }
        return frame.copy(owners = frame.owners.map { owner ->
            owner.copy(snapshot = StateSnapshot(states[owner.id]?.toString() ?: "{}", revisions[owner.id] ?: 0))
        })
    }

    fun problem(current: StateBaseline, proposed: StateCommit): String? {
        proposed.problem?.let { return it }
        if (current.schema != proposed.schema) return "状态框架在回复期间已修改"
        val owners = current.owners.associateBy { it.id }
        if (proposed.observed.any { owners[it.id] != it }) return "状态已由另一轮或手动编辑更新"
        return null
    }
}
