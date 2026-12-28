package com.example.ourworld.feature.ai

import com.example.ourworld.core.data.ApiError
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.core.data.LocalModelMessage
import com.example.ourworld.feature.ai.state.CURRENT_STATE_PROTOCOL
import com.example.ourworld.feature.ai.state.CURRENT_STATE_RULE
import com.example.ourworld.feature.ai.state.FULL_CURRENT_STATE_RULE
import com.example.ourworld.feature.ai.state.FULL_CURRENT_STATE_PROTOCOL
import com.example.ourworld.feature.ai.state.STATE_PLAN_RECEIVE_LIMIT
import com.example.ourworld.feature.ai.state.StateBaseline
import com.example.ourworld.feature.ai.state.StatePlanChange
import com.example.ourworld.feature.ai.state.StatePlanIssue
import com.example.ourworld.feature.ai.state.currentStateSchema
import com.example.ourworld.feature.ai.state.inspectCurrentStateChanges
import com.example.ourworld.feature.ai.state.inspectFullCurrentStateChanges
import com.example.ourworld.feature.ai.state.missingCurrentStateMessage
import com.example.ourworld.feature.ai.state.mainlineStateSnapshot

/** Both editors use the same field definitions for generation and validation. */
internal class CurrentStateRequest(val baseline: StateBaseline, payload: String, val fullSnapshot:Boolean=false) {
    private val system = listOf(
        mainlineRuleBlock(if(fullSnapshot) listOf(FULL_CURRENT_STATE_RULE,FULL_CURRENT_STATE_PROTOCOL)
            else listOf(CURRENT_STATE_RULE, CURRENT_STATE_PROTOCOL)),
        mainlineStateSnapshot(baseline),
    ).filter(String::isNotBlank).joinToString("\n")
    val messages = listOf(LocalModelMessage("system", system), LocalModelMessage("user", payload))

    fun decode(raw: String): List<StatePlanChange> {
        val result = if(fullSnapshot) inspectFullCurrentStateChanges(raw,baseline) else inspectCurrentStateChanges(raw, baseline)
        val problem=if(result.missing.isNotEmpty())missingCurrentStateMessage(result.missing)
            else (result.issue ?: StatePlanIssue.Format).label
        return result.plan?.changes ?: throw ApiError(422,
            "角色状态生成未通过校验（$problem），本轮尚未发送正文；输入已保留。")
    }
}

internal suspend fun LocalModelClient.generateStateJson(request: CurrentStateRequest, capture: StateJsonCapture? = null): String {
    val packet = StringBuilder()
    var reason = ""
    var refused = false
    reply(request.messages, maxOutputTokens = 4096, readTimeoutMillis = 180_000, streamApi = false,
        statePlanSchema = currentStateSchema(request.baseline,request.fullSnapshot),
        onPublicReply = capture?.let { it::observe }, onRefusal = { refused = true },
        onFinishReason = { reason = it.lowercase() }).collect { chunk ->
        if (chunk.length > STATE_PLAN_RECEIVE_LIMIT - packet.length)
            throw ApiError(422, "角色状态生成超过接收范围，本轮尚未发送正文；输入已保留。")
        packet.append(chunk)
    }
    if (refused || reason != "stop")
        throw ApiError(422, "角色状态生成未完整结束，本轮尚未发送正文；输入已保留。")
    return packet.toString()
}
