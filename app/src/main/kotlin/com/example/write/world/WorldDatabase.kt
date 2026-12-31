package com.example.write.world

import android.database.sqlite.SQLiteDatabase
import com.example.ourworld.core.data.requireChatStorage
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.activeCreativeCopy
import com.example.ourworld.feature.ai.CreativeStore
import com.example.ourworld.feature.ai.playerRoleFor
import com.example.ourworld.feature.ai.queryList
import com.example.ourworld.feature.ai.normalizePlotSummary
import com.example.ourworld.feature.ai.values
import com.example.write.novel.recordSceneNovelTurn
import com.example.write.contacts.contactExchanges
import org.json.JSONArray
import org.json.JSONObject

// Settings and event log only. Never duplicate the copy catalog, role profiles or the
// writer's chapter memory. One row per event avoids exceeding CursorWindow on long chats.
internal fun createWorldTables(db: SQLiteDatabase) {
    db.execSQL("""CREATE TABLE scene_settings(
        copy_id TEXT PRIMARY KEY REFERENCES copies(id) ON DELETE CASCADE,
        goal TEXT NOT NULL, places TEXT NOT NULL, place TEXT NOT NULL, notes TEXT NOT NULL, casts TEXT NOT NULL
    )""")
    db.execSQL("""CREATE TABLE scene_events(
        copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE,
        tick INTEGER NOT NULL, place TEXT NOT NULL, clock_label TEXT NOT NULL,
        witnesses TEXT NOT NULL, turn TEXT,
        PRIMARY KEY(copy_id,tick)
    )""")
}

internal fun JSONArray.strings() = List(length()) { getString(it) }

internal fun decodeCasts(value: String): Map<String, List<String>> {
    val obj = JSONObject(value)
    return obj.keys().asSequence().associateWith { key -> obj.getJSONArray(key).strings() }
}

internal fun encodeCasts(casts: Map<String, List<String>>) = JSONObject().apply {
    casts.forEach { (place, ids) -> put(place, JSONArray(ids)) }
}.toString()

private fun decodeSelections(value: String): Map<String, String> {
    val json = JSONObject(value)
    return json.keys().asSequence().associateWith { key -> json.getString(key) }
}

internal fun encodeTurn(turn: WorldTurn): String = JSONObject()
    .put("id", turn.id).put("words", turn.userText)
    .apply { if (turn.memoryCycle != 0L) put("memoryCycle", turn.memoryCycle) }
    .apply { if (turn.roleStates.isNotEmpty()) put("roleStates", JSONObject(turn.roleStates)) }
    .apply { turn.plotReference?.let { put("plotReference",it) } }
    .apply { if (turn.sessionReference.isNotBlank()) put("sessionReference", turn.sessionReference) }
    .apply { turn.splitInput?.let { put("splitInput", JSONObject().put("scene", it.scene).put("dialogue", it.dialogue)) } }
    .apply { if (turn.replies.isEmpty() && turn.userText.isNotBlank()) put("withdrawnReplies", true) }
    .put("replies", JSONArray().apply {
        for (r in turn.replies) put(JSONObject().put("id", r.roleId).put("name", r.name)
            .put("text", r.text).put("state", r.state).apply { r.materialPart?.let { put("part", it) } })
    }).toString().also { requireChatStorage(it) }

internal fun decodeTurn(value: String, event: WorldVisit, conversationId: String = sceneDefaultId(event.place)): WorldTurn {
    val json = JSONObject(value)
    val replies = json.getJSONArray("replies")
    // Old plain records may contain these labels verbatim. Only the optional object selects split mode.
    val splitInput = json.optJSONObject("splitInput")?.let { data ->
        val scene = data.opt("scene") as? String
        val dialogue = data.opt("dialogue") as? String
        if (scene == null || dialogue == null) null else WorldInput(scene, dialogue).takeIf { it.hasText }
    }
    return WorldTurn(json.getString("id"), event.place, json.getString("words"),
        List(replies.length()) { i ->
            val r = replies.getJSONObject(i)
            WorldReply(r.getString("name"), r.getString("text"), r.getString("id"), r.getString("state"),
                if (r.has("part")) r.getInt("part") else null)
        }, event.tick, event.time, event.witnesses, conversationId, splitInput, json.opt("plotReference") as? String,
        json.optJSONObject("roleStates")?.let { states ->
            states.keys().asSequence().associateWith { states.getString(it) }
        }.orEmpty(), json.optLong("memoryCycle"), json.optString("sessionReference"))
}

/**
 * Delete source rows and their live scene-material index inside the caller's transaction.
 * Accepted chapters and explicitly posted shared notes are independent authored artifacts.
 */
internal fun SQLiteDatabase.deleteWorldChildren(copy: String, places: Set<String>, sessions: List<WorldConversation>) {
    fun erase(where: String, args: Array<String>) {
        execSQL(
            """DELETE FROM novel_material_order WHERE copy_id=? AND source=1 AND event_tick IN (
                SELECT tick FROM scene_events WHERE $where)""", arrayOf(copy) + args,
        )
        delete("scene_events", where, args)
    }
    for (place in places) {
        val args = arrayOf(copy, place)
        erase("copy_id=? AND place=?", args)
        delete("scene_conversations", "copy_id=? AND place=?", args)
    }
    for (session in sessions.filterNot { it.place in places }) {
        val args = arrayOf(copy, session.place, session.id)
        // A legacy turn might not have an explicit session_id yet. Bare place visits
        // are not part of any session and should stay when deleting one conversation.
        if (session.id == sceneDefaultId(session.place)) {
            erase("""copy_id=? AND place=? AND (conversation_id=? OR
                (conversation_id IS NULL AND (turn IS NOT NULL OR rewound=1)))""", args)
        } else erase("copy_id=? AND place=? AND conversation_id=?", args)
        delete("scene_conversations", "copy_id=? AND place=? AND id=?", args)
    }
}

internal class WorldDatabase(private val store: CreativeStore) : WorldStore {
    // Only a tap in the copy picker writes the shared selection. Resuming a room never does.
    override suspend fun select(id: String) { store.select(id) }

    override suspend fun read(): WorldBook = transaction { readBook() }
    override suspend fun syncPlot(copy:String) { store.plotSync.sync(copy) }
    override fun plotTurnCommitted(copy:String) { store.plotSync.request(copy) }
    override fun contactHistory(copy: String, roles: List<String>) = transaction { contactExchanges(copy, recipients = roles) }

    override fun sessionOverview(world: World): String = transaction {
        val session = world.activeConversationId ?: return@transaction ""
        queryList("""SELECT p.local_text,EXISTS(SELECT 1 FROM plot_turn q WHERE q.copy_id=p.copy_id
            AND q.kind=1 AND q.scope=p.scope AND q.seq>p.seq)
            FROM plot_step p JOIN copies c ON c.id=p.copy_id
            WHERE p.copy_id=? AND p.kind=1 AND p.scope=? AND c.auto_overview=1
            AND p.seq>(SELECT plot_floor FROM overview_reset WHERE singleton=1)
            ORDER BY p.seq DESC LIMIT 1""", arrayOf(world.id, session)) {
            val text = normalizePlotSummary(getString(0))
            if (getInt(1) != 0 && text.isNotBlank()) "已保存到上次整理进度，后续以最近正文为准。\n" + text else text
        }.singleOrNull().orEmpty()
    }

    override fun stageStates(before: World, turnId: String, states: Map<String, String>) = transaction {
        if (readBook().active != before || !before.memoryEnabled)
            throw ApiError(409, "会话或角色已更改，请重新发送。")
        val session = requireNotNull(before.activeConversationId)
        val json = JSONObject(states).toString()
        requireChatStorage(json)
        insertOrThrow("scene_state_attempts", null, values("id" to turnId, "copy_id" to before.id,
            "conversation_id" to session, "states" to json))
        val stored = queryList("SELECT states FROM scene_state_attempts WHERE id=?", arrayOf(turnId)) {
            JSONObject(getString(0))
        }.single()
        stored.keys().asSequence().associateWith { stored.getString(it) }
    }

    override fun discardStates(turnId: String) {
        store.writableDatabase.delete("scene_state_attempts", "id=?", arrayOf(turnId))
    }

    private fun SQLiteDatabase.readBook(): WorldBook {
        val ids = queryList("SELECT id,name FROM copies ORDER BY rowid") { World(getString(0), getString(1)) }
        val active = activeCreativeCopy()
        return WorldBook(ids.map { if (it.id == active?.id) expand(it) else it }, active?.id, active?.explicit == true)
    }

    private fun SQLiteDatabase.expand(copy: World): World {
        val args = arrayOf(copy.id)
        val base = queryList(
            """SELECT goal,places,place,notes,casts,selected_conversations,event_high_water
                FROM scene_settings WHERE copy_id=?""", args,
        ) {
            copy.copy(goal = getString(0), places = JSONArray(getString(1)).strings(),
                place = getString(2), notes = getString(3), casts = decodeCasts(getString(4)),
                selectedConversations = decodeSelections(getString(5)), tick = getLong(6), usesSavedConversations = true)
        }.singleOrNull() ?: copy
        // Plain role profiles and shared canon only. No unpublished input or private role state.
        val cast = queryList("SELECT id,name,profile FROM creative_characters WHERE copy_id=? ORDER BY rowid", args) {
            WorldRole(name = getString(1), persona = getString(2), id = getString(0))
        }
        val conversations = queryList(
            "SELECT id,place,title,role_ids,created_tick,memory_cycle,role_fields FROM scene_conversations WHERE copy_id=? ORDER BY rowid", args
        ) {
            WorldConversation(getString(0), getString(1), getString(2),
                if (isNull(3)) null else JSONArray(getString(3)).strings(), getLong(4), getLong(5), getString(6))
        }
        val visits = mutableListOf<WorldVisit>()
        val turns = mutableListOf<WorldTurn>()
        var tick = base.tick
        var time = ""
        rawQuery("SELECT tick,place,clock_label,witnesses,turn,conversation_id,rewound FROM scene_events WHERE copy_id=? ORDER BY tick", args).use {
            while (it.moveToNext()) {
                val eventTick = it.getLong(0)
                tick = maxOf(tick, eventTick)
                time = it.getString(2)
                if (it.getInt(6) != 0) continue
                val event = WorldVisit(eventTick, it.getString(1), time, JSONArray(it.getString(3)).strings())
                if (it.isNull(4)) visits += event else turns += decodeTurn(
                    it.getString(4), event, it.getString(5) ?: sceneDefaultId(event.place),
                )
            }
        }
        return base.copy(roles = cast, visits = visits, turns = turns, tick = tick, time = time,
            savedConversations = conversations, mainline = store.mainlineContextForModel(this, copy.id),
            playerRole = playerRoleFor(copy.id)).refreshMemories()
    }

    /** Role's own witnessed history; never export sibling scenes they did not attend. */
    suspend fun roleEvidence(copy: String, role: String, thread: String?): List<String> = transaction {
        val cutoff = if (thread == null) Long.MAX_VALUE else queryList(
            """SELECT MAX(l.seq) FROM novel_material_order l JOIN messages m ON l.origin_id=CAST(m.id AS TEXT)
                  JOIN threads t ON t.id=m.thread_id WHERE l.copy_id=? AND l.source=0 AND
                  t.copy_id=l.copy_id AND t.id=? AND m.role='assistant'""", arrayOf(copy, thread),
        ) { if (isNull(0)) 0L else getLong(0) }.single()
        val result = mutableListOf<String>()
        rawQuery(
            """SELECT s.tick,s.place,s.clock_label,s.witnesses,s.turn,s.conversation_id FROM scene_events s
                WHERE s.copy_id=? AND s.rewound=0 AND s.turn IS NOT NULL AND (?='1' OR EXISTS(
                    SELECT 1 FROM novel_material_order n WHERE n.copy_id=s.copy_id AND n.source=1
                    AND n.event_tick=s.tick AND n.seq<=CAST(? AS INTEGER) AND n.legacy=0))
                ORDER BY s.tick DESC LIMIT 120""",
            arrayOf(copy, if (thread == null) "1" else "0", cutoff.toString()),
        ).use { rows ->
            while (result.size < 5 && rows.moveToNext()) {
                val witnesses = JSONArray(rows.getString(3)).strings()
                if (role !in witnesses) continue
                val place = rows.getString(1)
                val turn = decodeTurn(rows.getString(4), WorldVisit(rows.getLong(0), place, rows.getString(2), witnesses),
                    rows.getString(5) ?: sceneDefaultId(place))
                val evidence = listOf(turn.userText) + turn.replies.map { "${it.name}：${it.text}" }
                result += "$place：${evidence.filter(String::isNotBlank).joinToString("；")}"
            }
        }
        result.asReversed()
    }

    override fun recall(before: World, after: World, line: WorldLine) {
        // The legacy chapter writer checks message IDs, which do not change when editing scene facts.
        // Do not let an already-running chapter summary reinstall a pre-withdrawal mirror.
        if (!store.storyMemoryLock.tryLock()) throw ApiError(409, "正在整理章节概要，请稍后重试撤回。")
        try {
            transaction {
                if (readBook().active != before) throw ApiError(409, "记录已更改，请重新打开。")
                retractWorldLine(before, after, line)
            }
        } finally { store.storyMemoryLock.unlock() }
    }

    override fun commit(before: World, after: World) = transaction {
        if (readBook().active != before) throw ApiError(409, "副本、人物或场景已更改，本轮未保存，请重新打开。")
        check(before.id == after.id && after.tick - before.tick in 0L..1L)
        val removedPlaces = before.places.toSet() - after.places.toSet()
        val nextIds = after.conversations.mapTo(hashSetOf()) { it.id }
        val deletedSessions = before.conversations.filter { it.id !in nextIds }
        val removedIds = deletedSessions.mapTo(hashSetOf()) { it.id }
        deleteWorldChildren(before.id, removedPlaces, deletedSessions)
        val settings = values("copy_id" to after.id, "goal" to after.goal, "places" to JSONArray(after.places).toString(),
            "place" to after.place, "notes" to after.notes, "casts" to encodeCasts(after.casts),
            "selected_conversations" to JSONObject(after.selectedConversations).toString(),
            "event_high_water" to after.tick)
        if (update("scene_settings", settings, "copy_id=?", arrayOf(after.id)) == 0) {
            insertOrThrow("scene_settings", null, settings)
        }
        val kept = after.turns.mapTo(HashSet()) { it.id }
        for (removed in before.turns.filterNot { it.id in kept || it.place in removedPlaces || it.conversationId in removedIds }) {
            check(removed.conversationId == before.activeConversationId)
            // Keep only timing metadata, not withdrawn text, voice, states or witness history.
            check(update("scene_events", values("turn" to null, "witnesses" to "[]", "rewound" to 1),
                "copy_id=? AND tick=? AND conversation_id=? AND rewound=0",
                arrayOf(before.id, removed.tick.toString(), removed.conversationId)) == 1)
        }
        val original = before.savedConversations.associateBy { it.id }
        after.savedConversations.filter { original[it.id] != it }.forEach { session ->
            writeConversation(after.id, session)
            val priorSession = original[session.id]
            if (session.memoryCycle != (priorSession?.memoryCycle ?: 0L) || session.roleFields != priorSession?.roleFields) {
                check(update("scene_conversations", values("memory_cycle" to session.memoryCycle, "role_fields" to session.roleFields),
                    "copy_id=? AND id=?", arrayOf(after.id, session.id)) == 1)
                // 只重写含状态的回合，保留原文、角色、剧情引用和撤回顺序。
                val prior = before.turns.associateBy { it.id }
                compileStatement("""UPDATE scene_events SET turn=?, state_revision=state_revision+1
                    WHERE copy_id=? AND tick=? AND rewound=0""").use { statement ->
                    for (turn in after.turns) if (turn.conversationId == session.id && prior[turn.id] != turn) {
                        check(prior.getValue(turn.id).withoutRoleState() == turn.withoutRoleState())
                        statement.bindString(1, encodeTurn(turn))
                        statement.bindString(2, after.id)
                        statement.bindLong(3, turn.tick)
                        check(statement.executeUpdateDelete() == 1)
                    }
                }
            }
        }
        if (after.tick > before.tick) {
            val turn = after.turns.lastOrNull()?.takeIf { it.tick == after.tick }
            if (turn != null && before.memoryEnabled) {
                if (delete("scene_state_attempts", "id=? AND copy_id=? AND conversation_id=?",
                        arrayOf(turn.id, before.id, turn.conversationId)) != 1)
                    throw ApiError(409, "本轮角色状态已失效，请重新发送。")
            }
            val attendees = turn?.witnesses ?: after.visits.last().witnesses
            insertOrThrow("scene_events", null, values("copy_id" to after.id, "tick" to after.tick,
                "place" to after.place, "clock_label" to after.time, "witnesses" to JSONArray(attendees).toString(),
                "turn" to turn?.let(::encodeTurn), "conversation_id" to turn?.conversationId))
            if (turn != null) recordSceneNovelTurn(after.id, turn.tick, turn.id, turn.userText, turn.replies.size)
        }
        Unit
    }

    private fun <T> transaction(block: SQLiteDatabase.() -> T): T {
        val db = store.writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val result = db.block()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }
}
