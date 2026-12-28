package com.example.write.world

import com.example.ourworld.feature.ai.state.*
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.CurrentStateRequest
import org.json.JSONArray
import org.json.JSONObject

// 每个变动回合保存对应角色的完整快照。按会话与角色 ID 回放，撤回后自然回到上一次。
internal fun World.currentState(roleId: String): String =
    if (!memoryEnabled) "{}" else localTurns.asReversed().firstNotNullOfOrNull { it.roleStates[roleId] } ?: "{}"

internal fun World.roleBaseline(cast: List<WorldRole>, staged: Map<String, String> = emptyMap()) =
    StateBaseline(StateSchema.characterDefaults(), cast.map {
        StateOwner(it.id, it.name, StateScope.Role, StateSnapshot(staged[it.id] ?: currentState(it.id)))
    })

/** Only prior turns witnessed by the current group can inform the shared request.
 * Never include the pending input, private mail or a previous memory cycle. */
internal fun World.currentStateRequest(): CurrentStateRequest {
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
    if (cycle <= 1L && mainline.isNotBlank()) payload.put("overviews", JSONArray().put(inheritedOverviewForPrompt()))
    return CurrentStateRequest(roleBaseline(cast), payload.toString())
}

internal suspend fun World.generateRoleStates(model: WorldModel): Map<String, String> {
    val request = currentStateRequest()
    val raw = model.complete(WorldRequest(present, null, request.messages, present.map { it.name }.toSet(),
        generation = request))
    val commit = prepareCurrentStateCommit(request.baseline, request.decode(raw))
    commit.problem?.let { throw ApiError(422, "角色状态生成未通过校验（$it），本轮尚未发送正文；输入已保留。") }
    return commit.writes.associate { it.owner.id to it.next }
}
