package com.example.ourworld.feature.ai

import com.example.ourworld.core.data.ApiError
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.core.data.LocalModelMessage
import com.example.ourworld.feature.ai.state.EXISTING_STATE_RULE
import com.example.ourworld.feature.ai.state.FULL_CURRENT_STATE_PROTOCOL
import com.example.ourworld.feature.ai.state.FULL_CURRENT_STATE_RULE
import com.example.ourworld.feature.ai.state.STATE_PLAN_RECEIVE_LIMIT
import com.example.ourworld.feature.ai.state.STATE_REPAIR_RULE
import com.example.ourworld.feature.ai.state.StateBaseline
import com.example.ourworld.feature.ai.state.StatePlanChange
import com.example.ourworld.feature.ai.state.StatePlanIssue
import com.example.ourworld.feature.ai.state.StatePlanParseResult
import com.example.ourworld.feature.ai.state.currentStateSchema
import com.example.ourworld.feature.ai.state.generationReferences
import com.example.ourworld.feature.ai.state.inspectFullCurrentStateChanges
import com.example.ourworld.feature.ai.state.mainlineStateSnapshot
import com.example.ourworld.feature.ai.state.missingCurrentStateMessage
import com.example.ourworld.feature.ai.state.snapshotTemplate
import kotlinx.coroutines.flow.catch
import org.json.JSONObject

/** Request-only signal: never load a saved draft or fold this into completed history / concurrency checks. */
internal fun statePlanningPayload(history: String, continuation: Boolean, text: String = "",
                                  scene: String = "", speech: String = "", addressee: String? = null): String {
    val cue = JSONObject().put("mode", if (continuation) "continue" else "input")
    addressee?.takeIf(String::isNotBlank)?.let { cue.put("addressee", it) }
    if (text.isNotBlank()) cue.put("text", text)
    if (!continuation && scene.isNotBlank()) cue.put("userScene", scene)
    if (!continuation && speech.isNotBlank()) cue.put("userSpeech", speech)
    return JSONObject(history).put("currentTurn", cue).toString()
}

internal fun mainlineStatePlanningPayload(history: String, text: String, input: CreativeInput?, keepDraft: Boolean): String {
    val sent = input?.takeIf { it.split && !keepDraft }
    return statePlanningPayload(history, keepDraft, text = if (sent == null) text else "",
        scene = sent?.scene.orEmpty(), speech = sent?.dialogue.orEmpty())
}

/** Both editors use the same field definitions for generation and validation. */
internal class CurrentStateRequest(
    val baseline: StateBaseline,
    private val payload: String,
    val correction: String? = null,
) {
    private val references = baseline.generationReferences()
    private val system = listOf(
        mainlineRuleBlock(listOfNotNull(FULL_CURRENT_STATE_RULE, FULL_CURRENT_STATE_PROTOCOL,
            correction?.let { "$STATE_REPAIR_RULE\n$it" })),
        mainlineStateSnapshot(references),
        if (references.owners.any { it.snapshot.json != "{}" }) EXISTING_STATE_RULE else "",
        "【本轮输出格式】\n" + snapshotTemplate(baseline),
    ).filter(String::isNotBlank).joinToString("\n")
    val messages = listOf(LocalModelMessage("system", system), LocalModelMessage("user", payload))

    private fun problem(result: StatePlanParseResult): String = when (result.issue) {
        StatePlanIssue.Missing -> missingCurrentStateMessage(result.missing)
        StatePlanIssue.Placeholder -> result.issue.label + " " +
            result.missing.joinToString("、") { (target, path) -> "$target $path" }
        else -> (result.issue ?: StatePlanIssue.Format).label
    }

    private fun checked(result: StatePlanParseResult): List<StatePlanChange> =
        result.plan?.changes ?: throw ApiError(422,
            "角色状态生成未通过校验（" + problem(result) + "），本轮尚未发送正文；输入已保留。")

    fun decode(raw: String) = checked(inspectFullCurrentStateChanges(raw, baseline))

    // Retry only a completed but unusable packet. Never resend transport failures,
    // refusals or truncated output. No raw failed output enters either prompt.
    suspend fun generate(send: suspend (CurrentStateRequest) -> String): List<StatePlanChange> {
        val result = inspectFullCurrentStateChanges(send(this), baseline)
        return when (result.issue) {
            StatePlanIssue.Missing, StatePlanIssue.Placeholder, StatePlanIssue.Type,
            StatePlanIssue.Format, StatePlanIssue.Operation -> {
                val repair = CurrentStateRequest(baseline, payload, problem(result))
                repair.decode(send(repair))
            }
            else -> checked(result)
        }
    }
}

internal suspend fun LocalModelClient.generateStateJson(request: CurrentStateRequest, capture: StateJsonCapture? = null): String {
    val packet = StringBuilder()
    var reason = ""
    var refused = false
    reply(request.messages, maxOutputTokens = 4096, readTimeoutMillis = 180_000, streamApi = false,
        statePlanSchema = currentStateSchema(request.baseline, fullSnapshot = true),
        onPublicReply = capture?.let { it::observe }, onRefusal = { refused = true },
        onFinishReason = { reason = it.lowercase() }).catch { failure ->
        if (failure is ApiError && failure.status == 408)
            throw ApiError(408, "生成角色状态超时，本轮尚未发送正文，输入已保留。" +
                failure.message.orEmpty(), failure.issue)
        throw failure
    }.collect { chunk ->
        if (chunk.length > STATE_PLAN_RECEIVE_LIMIT - packet.length)
            throw ApiError(422, "角色状态生成超过接收范围，本轮尚未发送正文；输入已保留。")
        packet.append(chunk)
    }
    if (refused || reason != "stop")
        throw ApiError(422, "角色状态生成未完整结束，本轮尚未发送正文；输入已保留。")
    return packet.toString()
}
