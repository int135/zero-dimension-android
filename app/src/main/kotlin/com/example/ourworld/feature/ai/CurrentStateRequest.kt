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
import com.example.ourworld.feature.ai.state.CAST_STATE_RULE
import com.example.ourworld.feature.ai.state.StatePlan
import com.example.ourworld.feature.ai.state.asksAboutState
import com.example.ourworld.feature.ai.state.explicitFacts
import com.example.ourworld.feature.ai.state.initialStateReference
import com.example.ourworld.feature.ai.state.onStage
import com.example.ourworld.feature.ai.state.prepareCurrentStateCommit
import com.example.ourworld.feature.ai.state.stateValue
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

internal const val OVERVIEW_GUIDE = "全文概要用于衔接整体剧情，当前会话概要用于衔接眼前的事件与关系。概要只作背景，不代表每个人都知情。较新的正文和本轮明确变化优先，写正文时以本轮已核对的角色状态为准。"

/** Both editors use the same field definitions for generation and validation. */
internal class CurrentStateRequest(
    val baseline: StateBaseline,
    private val payload: String,
    val correction: String? = null,
    val inferCast: Boolean = false,
) {
    private val references = baseline.generationReferences()
    private val system = listOf(
        mainlineRuleBlock(listOfNotNull(FULL_CURRENT_STATE_RULE, FULL_CURRENT_STATE_PROTOCOL,
            if (JSONObject(payload).has("overviews")) "overviews 中 full 是全文概要，session 是当前会话概要，early 是早期摘要。结合概要、最近正文、轮初档案和本轮输入规划状态，概要不代表角色亲历，避免用旧情节覆盖新变化。" else null,
            if (inferCast) CAST_STATE_RULE else "roles 是当前会话全部在场角色，逐人填写。以 place 为场景背景，依据本轮动作和最近已确认的位置确定具体地点，不随意切换场景。",
            correction)),
        initialStateReference(references),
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

    private fun checked(result: StatePlanParseResult): StatePlan =
        result.plan ?: throw ApiError(422,
            "角色状态生成未通过校验（" + problem(result) + "），本轮尚未发送正文；输入已保留。")

    private fun inspect(raw: String) = inspectFullCurrentStateChanges(raw, baseline, inferCast)
    fun decode(raw: String) = checked(inspect(raw)).changes

    // Explicit scene changes can flag missed fields even if other fields changed.
    // The model still supplies all values. Speech is never projected as a fact.
    private fun reviewInstruction(plan: StatePlan): String? {
        val cue = JSONObject(payload).optJSONObject("currentTurn") ?: return null
        val scene = cue.optString("userScene")
        if (scene.isNotBlank()) {
            val missed = baseline.explicitFacts(scene).mapNotNull { fact ->
                val owner = baseline.owners.singleOrNull { it.target == fact.target } ?: return@mapNotNull null
                val old = JSONObject(owner.snapshot.json).stateValue(fact.path) as? String ?: return@mapNotNull null
                val value = fact.value as? String ?: return@mapNotNull null
                val next = plan.changes.firstOrNull { it.target == owner.target && it.path == fact.path }
                if (value !in old && (owner.target in plan.offstage || next?.value == old))
                    "${owner.target} ${fact.path}" else null
            }.distinct()
            if (missed.isNotEmpty()) return "重新核对 userScene 明确指定的角色和变化，尤其是" +
                missed.joinToString("、") + "。按本轮情境填写变化后的具体值，重新输出完整模板。"
        }
        if (plan.changes.isEmpty()) return null
        val speech = cue.optString("userSpeech")
        val text = speech.ifBlank { cue.optString("text") }.trimEnd()
        if (cue.optString("mode") != "continue" && scene.isBlank()) {
            if (asksAboutState(text) || text.endsWith("？") || text.endsWith("?")) return null
            if (speech.isBlank() && !actionCue.containsMatchIn(text)) return null
        }
        val proposed = prepareCurrentStateCommit(baseline.onStage(plan.offstage), plan.changes, fullSnapshot = true)
        if (proposed.problem != null || proposed.writes.isNotEmpty()) return null
        return "上次所有字段和轮初档案完全相同。请重新核对最新场景和本轮推进，尤其是角色现在在哪里、在做什么。纠正漏掉的变化，确实未变则保留。重新输出完整模板。"
    }

    // At most one repair or review. Never resend transport failures,
    // refusals or truncated output. No raw failed output enters either prompt.
    suspend fun generate(send: suspend (CurrentStateRequest) -> String): List<StatePlanChange> = generatePlan(send).changes

    suspend fun generatePlan(send: suspend (CurrentStateRequest) -> String): StatePlan {
        val result = inspect(send(this))
        val instruction = when (result.issue) {
            StatePlanIssue.Missing, StatePlanIssue.Placeholder, StatePlanIssue.Type,
            StatePlanIssue.Format, StatePlanIssue.Operation -> "$STATE_REPAIR_RULE\n" + problem(result)
            null -> reviewInstruction(checked(result)) ?: return checked(result)
            else -> return checked(result)
        }
        val repair = CurrentStateRequest(baseline, payload, instruction, inferCast)
        return checked(inspect(send(repair)))
    }
}

private val actionCue = Regex("到达|抵达|来到|走进|离开|换上|换成|脱下|穿上|受伤|开始|停下|放下|拿起")

internal suspend fun LocalModelClient.generateStateJson(request: CurrentStateRequest, capture: StateJsonCapture? = null): String {
    val packet = StringBuilder()
    var reason = ""
    var refused = false
    reply(request.messages, maxOutputTokens = 4096, readTimeoutMillis = 180_000, streamApi = false,
        statePlanSchema = currentStateSchema(request.baseline, fullSnapshot = true, inferCast = request.inferCast),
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
