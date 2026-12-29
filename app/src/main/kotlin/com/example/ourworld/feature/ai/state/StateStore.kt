package com.example.ourworld.feature.ai.state

import android.database.sqlite.SQLiteDatabase
import com.example.ourworld.feature.ai.CharacterMemoryField
import com.example.ourworld.feature.ai.CreativeCharacterMemory
import com.example.ourworld.feature.ai.clothingLabels
import com.example.ourworld.feature.ai.queryList
import com.example.ourworld.feature.ai.values
import org.json.JSONObject

// SQLite 保存各角色和场景最新版本。提交由会话层的同一事务包住。
internal object StateStore {
    fun create(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE creative_state_schemas(
            copy_id TEXT PRIMARY KEY REFERENCES copies(id) ON DELETE CASCADE, fields_json TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE creative_character_states(
            character_id TEXT PRIMARY KEY REFERENCES creative_characters(id) ON DELETE CASCADE,
            state_json TEXT NOT NULL, version INTEGER NOT NULL, updated INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE creative_scene_states(
            copy_id TEXT PRIMARY KEY REFERENCES copies(id) ON DELETE CASCADE,
            state_json TEXT NOT NULL, version INTEGER NOT NULL, updated INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE creative_state_turns(
            input_id INTEGER PRIMARY KEY REFERENCES messages(id) ON DELETE CASCADE,
            reply_id INTEGER NOT NULL UNIQUE REFERENCES messages(id) ON DELETE CASCADE,
            problem TEXT, changed INTEGER NOT NULL)""")
    }

    fun createUndo(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE creative_state_turns ADD COLUMN undo_schema TEXT")
        db.execSQL("""CREATE TABLE creative_state_undo(
            reply_id INTEGER NOT NULL REFERENCES creative_state_turns(reply_id) ON DELETE CASCADE,
            scope TEXT NOT NULL, owner_id TEXT NOT NULL, before_json TEXT NOT NULL,
            before_version INTEGER NOT NULL, after_version INTEGER NOT NULL,
            PRIMARY KEY(reply_id,scope,owner_id))""")
        db.execSQL("CREATE INDEX creative_state_undo_owner ON creative_state_undo(scope,owner_id,after_version)")
    }

    fun recordUndo(db: SQLiteDatabase, replyId: Long, writes: List<StateWrite>) {
        for ((owner, _) in writes) {
            db.insertOrThrow("creative_state_undo", null, values(
                "reply_id" to replyId, "scope" to owner.scope.name, "owner_id" to owner.id,
                "before_json" to owner.snapshot.json, "before_version" to owner.snapshot.version,
                "after_version" to owner.snapshot.version + 1,
            ))
        }
    }

    fun read(db: SQLiteDatabase, copy: String, legacy: List<CharacterMemoryField>): StateBaseline {
        val schema = db.queryList("SELECT fields_json FROM creative_state_schemas WHERE copy_id=?", arrayOf(copy)) {
            StateSchema.decode(getString(0))
        }.singleOrNull() ?: run {
            // 仅没有保存过框架的副本采用推荐字段；保留自定义框架，包括手动清空的空框架。
            val fields = legacy.mapNotNull { field ->
                val path = statePointer(field.title)
                StateField(field.id, path).takeIf { statePath(path) != null && path != OVERVIEW_PATH }
            }
            if (fields.isEmpty()) StateSchema.characterDefaults() else StateSchema(fields)
        }
        val owners = db.queryList(
            """SELECT c.id,c.name,c.current_memory,s.state_json,s.version FROM creative_characters c
                LEFT JOIN creative_character_states s ON s.character_id=c.id WHERE c.copy_id=? ORDER BY c.rowid""",
            arrayOf(copy),
        ) {
            val before = if (!isNull(3)) StateSnapshot(schema.roleSnapshot(getString(3)).toString(), getLong(4)) else {
                // 旧概述与自定义值作为初始状态读取。实际写入后不再回退到旧记忆。
                val memory = CreativeCharacterMemory.decode(getString(2))
                val initial = JSONObject()
                val roleFields = schema.forScope(StateScope.Role)
                val matched = roleFields.mapTo(mutableSetOf()) { it.id }
                roleFields.forEach { field ->
                    val oldField = legacy.firstOrNull { it.id == field.id }
                    val value = when {
                        field.id == "overview" -> memory.overview(legacy.filterNot { it.id in matched })
                        field.id in memory.fieldsAfterSummary -> memory[field.id]
                        memory.snapshot == null && oldField != null &&
                            (oldField.title !in clothingLabels || !memory.hasClothingState) -> memory[field.id]
                        else -> ""
                    }
                    if (value.isNotBlank() && field.kind == StateKind.Text) initial.putStateValue(field.path, value)
                }
                StateSnapshot(initial.toString())
            }
            StateOwner(getString(0), getString(1), StateScope.Role, before)
        }
        val scene = db.queryList("SELECT state_json,version FROM creative_scene_states WHERE copy_id=?", arrayOf(copy)) {
            StateSnapshot(getString(0), getLong(1))
        }.singleOrNull() ?: StateSnapshot()
        val sceneOwner = StateOwner(copy, SCENE_TARGET, StateScope.Scene, scene)
        return StateBaseline(schema, if (schema.forScope(StateScope.Scene).isEmpty()) owners else owners + sceneOwner)
    }

    fun saveSchema(db: SQLiteDatabase, copy: String, current: StateBaseline, next: StateSchema): Boolean {
        val nextById = next.fields.associateBy { it.id }
        val oldByScope = StateScope.entries.associateWith(current.schema::forScope)
        val nextByScope = StateScope.entries.associateWith { scope -> next.forScope(scope).associateBy { it.id } }
        val writes = mutableListOf<StateWrite>()
        for (owner in current.owners) {
            val before = JSONObject(owner.snapshot.json)
            val after = JSONObject()
            for (field in oldByScope.getValue(owner.scope)) {
                val value = before.stateValue(field.path) ?: continue
                val replacement = nextByScope.getValue(owner.scope)[field.id]
                // 有值的字段先清空再换范围或改为不兼容的类型，避免悄悄丢掉旧状态。
                if (replacement == null) {
                    if (field.id in nextById) return false
                    continue
                }
                if (replacement.kind != field.kind && !replacement.kind.accepts(value)) return false
                after.putStateValue(replacement.path, value)
            }
            if (after.toString() != owner.snapshot.json || owner.snapshot.version == 0L) writes.add(StateWrite(owner, after.toString()))
        }
        db.insertWithOnConflict("creative_state_schemas", null, values("copy_id" to copy, "fields_json" to next.encode()),
            SQLiteDatabase.CONFLICT_REPLACE)
        writes.forEach { write(db, it) }
        return true
    }

    fun commit(db: SQLiteDatabase, current: StateBaseline, proposed: StateCommit): String? {
        proposed.problem?.let { return it }
        if (current.schema != proposed.schema) return "状态框架在回复期间已修改"
        val owners = current.owners.associateBy { it.scope to it.id }
        if (proposed.observed.any { owner -> owners[owner.scope to owner.id]?.snapshot != owner.snapshot }) {
            return "状态已由另一轮或手动编辑更新"
        }
        proposed.writes.forEach { write(db, it) }
        return null
    }

    private fun write(db: SQLiteDatabase, change: StateWrite) {
        val owner = change.owner
        val scene = owner.scope == StateScope.Scene
        val table = if (scene) "creative_scene_states" else "creative_character_states"
        val key = if (scene) "copy_id" else "character_id"
        check(db.insertWithOnConflict(table, null, values(key to owner.id, "state_json" to change.next,
            "version" to owner.snapshot.version + 1, "updated" to System.currentTimeMillis()),
            SQLiteDatabase.CONFLICT_REPLACE) != -1L)
    }
}
