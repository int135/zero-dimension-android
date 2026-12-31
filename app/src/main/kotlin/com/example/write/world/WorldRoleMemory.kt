package com.example.write.world

import com.example.ourworld.feature.ai.state.*
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.CurrentStateRequest
import com.example.ourworld.feature.ai.PlotReference
import com.example.ourworld.feature.ai.statePlanningPayload
import org.json.JSONArray
import org.json.JSONObject

internal val World.roleSchema: StateSchema
    get() = activeConversation?.roleFields?.let { StateSchema.decode(it) } ?: StateSchema.characterDefaults()

// Old scenes stored path names. Project them before both the details view and the prose request.
internal fun World.currentState(roleId: String): String {
    if (!memoryEnabled) return "{}"
    val raw = localTurns.asReversed().firstNotNullOfOrNull { it.roleStates[roleId] } ?: return "{}"
    return roleSchema.roleSnapshot(raw, includeOverview = false).toString()
}

internal fun World.roleBaseline(cast: List<WorldRole>, staged: Map<String, String> = emptyMap()) =
    StateBaseline(roleSchema, cast.map {
        StateOwner(it.id, it.name, StateScope.Role, StateSnapshot(staged[it.id] ?: currentState(it.id)))
    })

// Carry values across renames by field ID. Rewind must use the same schema as the current turn.
internal fun WorldTurn.remapRoleStates(before: StateSchema, after: StateSchema): WorldTurn {
    if (roleStates.isEmpty()) return this
    val previous = before.fields.associateBy { it.id }
    return copy(roleStates = roleStates.mapValues { (_, raw) ->
        val source = before.roleSnapshot(raw, includeOverview = false)
        val result = JSONObject()
        for (field in after.fields) {
            val old = previous[field.id] ?: continue
            val value = source.stateValue(old.path) ?: continue
            if (!field.kind.accepts(value)) throw ApiError(422, "已有记录与新类型不兼容，请新建其他字段。")
            result.putStateValue(field.path, value)
        }
        result.toString()
    })
}

internal fun WorldTurn.withoutRoleState() =
    copy(roleStates = emptyMap(), replies = replies.map { it.copy(state = "") })

internal fun World.sceneReference(local: String = ""): PlotReference =
    PlotReference("同副本全文概要", inheritedOverviewForPrompt(), session = local)

/** Only prior turns witnessed by the current group can inform the shared request.
 * Only the just-sent shared input is a separate cue; no private mail or saved drafts. */
internal fun World.currentStateRequest(text: String = "", continuation: Boolean = false,
                                       input: WorldInput? = null, addressee: String? = null,
                                       reference: PlotReference = sceneReference()): CurrentStateRequest {
    val cast = present
    val ids = cast.map { it.id }
    val cycle = requireNotNull(activeConversation).memoryCycle
    val roles = cast.map {
        JSONObject().put("target", "角色:" + it.name).put("name", it.name).put("profile", it.persona)
    }
    val turns = localTurns.filter {
        (cycle <= 1L || it.memoryCycle == cycle) && it.tick <= tick && it.witnesses.containsAll(ids)
    }.map { turn ->
        JSONObject().put("userScene", turn.splitInput?.scene.orEmpty())
            .put("userSpeech", turn.splitInput?.dialogue ?: turn.userText)
            .put("replies", JSONArray(turn.replies.map { reply ->
                JSONObject().put("name", cast.firstOrNull { it.id == reply.roleId }?.name ?: reply.name)
                    .put("text", reply.text)
            }))
    }
    val payload = JSONObject().put("roles", JSONArray(roles)).put("place", place)
        .put("completedTurns", JSONArray(turns))
    reference.attachTo(payload)
    return CurrentStateRequest(roleBaseline(cast), statePlanningPayload(payload.toString(), continuation,
        scene = input?.scene.orEmpty(), speech = input?.dialogue ?: text, addressee = addressee))
}

internal suspend fun World.generateRoleStates(model: WorldModel, text: String, continuation: Boolean,
                                             input: WorldInput?, addressee: String?,
                                             ensureCurrent: suspend () -> Unit,
                                             reference: PlotReference = sceneReference()): Map<String, String> {
    val request = currentStateRequest(text, continuation, input, addressee, reference)
    val changes = request.generate { outgoing ->
        if (outgoing.correction != null) ensureCurrent()
        model.complete(WorldRequest(present, null, outgoing.messages, present.map { it.name }.toSet(),
            generation = outgoing))
    }
    val commit = prepareCurrentStateCommit(request.baseline, changes, fullSnapshot = true)
    commit.problem?.let { throw ApiError(422, "角色状态生成未通过校验（$it），本轮尚未发送正文；输入已保留。") }
    val changed = commit.writes.associate { it.owner.id to it.next }
    return request.baseline.owners.associate { it.id to (changed[it.id] ?: it.snapshot.json) }
}
