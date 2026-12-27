package com.example.write.world

import android.database.sqlite.SQLiteDatabase
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.values
import com.example.ourworld.feature.ai.queryList
import org.json.JSONObject

/** Durable address of the bubble the person actually saw; role names and list positions are mutable. */
internal data class WorldLine(val copy: String, val place: String, val chat: String, val tick: Long,
    val turnId: String, val roleId: String?)

internal fun WorldTurn.line(copy: String, roleId: String?) = WorldLine(copy, place, conversationId, tick, id, roleId)

private fun WorldLine.matches(t: WorldTurn) = t.tick == tick && t.id == turnId && t.place == place && t.conversationId == chat

/** Pre-feature records have implicit 1-based reply IDs. Keep survivors' original IDs forever. */
internal fun sceneReplyAtPart(turn: JSONObject, part: Int): JSONObject? {
    if (part < 1) return null
    val replies = turn.optJSONArray("replies") ?: return null
    for (i in 0 until replies.length()) {
        val reply = replies.optJSONObject(i) ?: continue
        if (reply.optInt("part", i + 1) == part) return reply
    }
    return null
}

internal fun World.withoutLine(line: WorldLine): World {
    if (id != line.copy || place != line.place || activeConversationId != line.chat) throw ApiError(409, "当前会话已更改。")
    val target = turns.singleOrNull { line.matches(it) } ?: throw ApiError(404, "这条消息已不存在。")
    if (line.roleId == null && target.isContinuation ||
        line.roleId != null && target.replies.count { it.roleId == line.roleId } != 1)
        throw ApiError(404, "这条消息已不存在。")
    // The original state journal stores cumulative snapshots, not enough evidence to reconstruct each field.
    // Invalidate only this conversation's affected suffix, fall back to intact earlier states. Keep its prose.
    val remaining = turns.mapNotNull { t ->
        if (t.place != target.place || t.conversationId != target.conversationId || t.tick < target.tick) return@mapNotNull t
        val kept = if (t.id == target.id) {
            if (line.roleId == null) return@mapNotNull null
            t.replies.mapIndexedNotNull { i, r -> if (r.roleId == line.roleId) null else r.copy(materialPart = r.materialPart ?: (i + 1)) }
        } else t.replies
        if (kept.isEmpty() && t.isContinuation) return@mapNotNull null
        t.copy(replies = kept.map { if (it.state.isEmpty()) it else it.copy(state = "") }, roleStates = emptyMap())
    }
    return copy(turns = remaining).refreshMemories()
}

/** Called in the same transaction as verifying the active snapshot. No tick reuse; no tombstone marker. */
internal fun SQLiteDatabase.retractWorldLine(before: World, after: World, line: WorldLine) {
    val target = before.turns.single { line.matches(it) }
    val old = before.turns.associateBy { it.tick }
    val keep = after.turns.associateBy { it.tick }
    val where = "copy_id=? AND place=? AND COALESCE(conversation_id,?)=? AND tick=? AND rewound=0 AND turn IS NOT NULL"
    fun args(t: WorldTurn) = arrayOf(before.id, t.place, sceneDefaultId(t.place), t.conversationId, t.tick.toString())
    // plot_step is canonical, but storePlotBatch(kind=0) also mirrors the generated chapter
    // summary into creative_story_memory (read by long-form continuation). Locate affected mirrors
    // before DELETE triggers remove the target's plot_turn.
    val mirrors = queryList("""SELECT p.scope,MIN(p.answer),t.story_order FROM plot_turn p
        JOIN threads t ON t.id=p.scope AND t.copy_id=p.copy_id
        WHERE p.copy_id=? AND p.kind=0 AND p.seq>=(
            SELECT seq FROM plot_turn WHERE copy_id=? AND kind=1 AND tick=?)
        GROUP BY p.scope,t.story_order""",arrayOf(before.id,before.id,target.tick.toString())) {
        Triple(getString(0),getLong(1),getLong(2))
    }
    val all = target.tick !in keep
    val ledger = "copy_id=? AND source=1 AND origin_id=? AND event_tick=?"
    val bind = arrayOf(before.id, target.id, target.tick.toString())
    if (all) {
        check(delete("scene_events", where, args(target)) == 1)
        delete("novel_material_order", ledger, bind)
    } else {
        val i = target.replies.indexOfFirst { it.roleId == line.roleId }
        check(i >= 0)
        // Keep all other (seq, part, origin) values intact, including references in accepted chapters.
        delete("novel_material_order", "$ledger AND part=?", bind + (target.replies[i].materialPart ?: (i + 1)).toString())
    }
    // Standard scene_edit/drop triggers invalidate affected plot steps and advance their version atomically.
    for (t in after.turns) if (old[t.tick] != t) {
        check(t.place == line.place && t.conversationId == line.chat && t.tick >= line.tick)
        check(update("scene_events", values("turn" to encodeTurn(t)), where, args(t)) == 1)
    }
    for ((scope, firstAnswer, _) in mirrors) {
        val prefix = queryList("""SELECT p.answer,s.local_text FROM plot_step s JOIN plot_turn p ON p.seq=s.seq
            WHERE p.copy_id=? AND p.kind=0 AND p.scope=? ORDER BY p.seq DESC LIMIT 1""",
            arrayOf(before.id,scope)) { getLong(0) to getString(1) }.singleOrNull()
        update("creative_story_memory",values("through" to (prefix?.first ?: 0L),"overview" to prefix?.second.orEmpty(),
            "failure" to ""), "thread_id=? AND through>=?",arrayOf(scope,firstAnswer.toString()))
    }
    // A later chapter's total includes earlier chapters even if it has no plot step itself.
    mirrors.minOfOrNull { it.third }?.let { firstOrder ->
        update("creative_story_memory",values("total" to "", "total_key" to ""),
            "thread_id IN (SELECT id FROM threads WHERE copy_id=? AND story_order>=?)",
            arrayOf(before.id,firstOrder.toString()))
    }
}
