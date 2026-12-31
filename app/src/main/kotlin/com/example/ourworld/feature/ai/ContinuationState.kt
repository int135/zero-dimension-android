package com.example.ourworld.feature.ai

import com.example.ourworld.feature.ai.state.OFFSTAGE
import com.example.ourworld.feature.ai.state.StateBaseline
import com.example.ourworld.feature.ai.state.StatePlan
import com.example.ourworld.feature.ai.state.inspectFullCurrentStateChanges
import com.example.ourworld.feature.ai.state.onStage
import com.example.ourworld.feature.ai.state.prepareCurrentStateCommit
import org.json.JSONArray
import org.json.JSONObject

// A preview is scoped to the same role identities, field definitions and chapter revisions.
internal fun StateBaseline.continuationKey(cycle: Long, recall: Boolean): String =
    JSONArray().put(cycle).put(recall).put(schema.encode()).put(JSONArray(owners.map {
        JSONArray().put(it.id).put(it.name).put(it.snapshot.version)
    })).toString()

internal fun offstageNote(targets: Set<String>): String = if (targets.isEmpty()) "" else
    "\n【本轮不在场】" + targets.joinToString("、") + "。不要安排这些角色出场或行动。"

// A role can leave between segments. Keep its last completed values for adoption
// and later re-entry, while omitting it from the current segment's prose snapshot.
internal fun StatePlan.continuationPacket(previous: String?): String {
    val states = previous?.let { JSONObject(it).getJSONObject("states") } ?: JSONObject()
    for ((target, fields) in changes.groupBy { it.target }) {
        states.put(target, JSONObject().apply { for (field in fields) put(field.path, field.value) })
    }
    for (target in offstage) if (!states.has(target)) states.put(target, OFFSTAGE)
    return JSONObject().put("states", states).toString()
}

internal fun StateBaseline.continuationPlan(packet: String?): StatePlan =
    packet?.let { inspectFullCurrentStateChanges(it, this, inferCast = true).plan }
        ?: throw StoryIssue("续写状态不完整，已保留预览。")

internal fun StateBaseline.withContinuationState(packet: String): StateBaseline {
    val plan = continuationPlan(packet)
    val commit = prepareCurrentStateCommit(onStage(plan.offstage), plan.changes, fullSnapshot = true)
    commit.problem?.let { throw StoryIssue(it) }
    val writes = commit.writes.associate { it.owner.id to it.next }
    return copy(owners = owners.map { owner ->
        writes[owner.id]?.let { owner.copy(snapshot = owner.snapshot.copy(json = it)) } ?: owner
    })
}
