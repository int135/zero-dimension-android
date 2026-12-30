package com.example.ourworld.feature.ai

import com.example.ourworld.feature.ai.state.StateBaseline
import com.example.ourworld.feature.ai.state.StateKind
import com.example.ourworld.feature.ai.state.stateValue
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*

/** Exact latest user-approved mainline full-state generation wording. */
internal const val APPROVED_HISTORY_EXTRACTION = "先为本轮正文准备每个角色完整、具体的状态，再由正文描写这一步。结合角色设定、轮初状态、已完成剧情，以及 currentTurn 中已发送的本轮输入。场景里明确发生的事记到对应角色；“我说”是用户已说的话，可引发在场角色的即时反应，但不能把话中的愿望、提问或假设记成已经发生。续写时根据已有剧情规划合理的下一步；若只是询问或没有变化，允许状态不变。没有初始资料时也要创作符合情境的具体初值，不用“未知”“不详”“待定”，只填本轮模板。"
internal const val APPROVED_HISTORY_CONTRACT = "只返回一个 JSON 对象，按下方格式逐项填写 states 中的每个角色和字段。键名原样保留，类型标记替换为具体值。数值和真假使用 JSON 数字和布尔值，文字列表使用字符串数组，确实没有条目时填 []。不得省略、删除或新增字段。"
// Retired sparse protocol must not be sent by either editor.
internal const val APPROVED_SCENE_EXTRACTION = "逐个角色生成当前状态。参考已有角色设定、已完成剧情和概要，以最新进展为准，未变化的字段保留原值。空状态需要初始化，首次填写也算变化；没有参考文本时自行生成合理的初始状态。"
internal const val APPROVED_SCENE_CONTRACT = "只返回 JSON 对象，stateChanges 为数组。每项照抄可写的 target 和 path，op 为 set 时提供符合字段类型的完整 value，remove 时省略 value。同一角色同一字段只提交一次。仅在没有可写字段或无需初始化且无变化时返回空数组。"
internal const val RETIRED_HISTORY_EXTRACTION = "根据当前已确认状态与已完成剧情，整理截至剧情末尾的角色状态。只记录有明确依据的新状态或实际变化；未变化的字段沿用原值，未知字段留空，不把计划和假设当作事实。"
internal const val RETIRED_HISTORY_CONTRACT = "只返回 JSON 对象，stateChanges 为数组；每项使用当前配置的 target、path、op、value 和 evidence，evidence 必须引用已完成剧情中的真实依据；无变化返回空数组。"
internal const val RETIRED_PLANNING_RULE = "根据当前已确认状态、本轮用户输入和相关剧情，规划本轮将实际发生的事件及对应的角色状态变化。只返回 JSON，未发生变化的字段无需提交。"
internal const val RETIRED_PLANNING_PROTOCOL = "只返回一个 JSON 对象，statePlan 为数组；每项包含 target、path、op，op=set 时附上完整 value，op=remove 时省略 value；只使用状态池中的可写目标和路径；无拟议变化返回空数组。"
internal const val RETIRED_PLANNED_NARRATIVE = "依据当前剧情和本轮已校验的状态规划自然续写，正文应体现计划中实际发生的状态变化，不得将尚未发生的计划描述为已发生的事实。"

internal fun JSONObject.fixtureSystem(): String {
    val messages = getJSONArray("messages")
    return (0 until messages.length()).map { messages.getJSONObject(it) }
        .filter { it.getString("role") == "system" }.joinToString("\n") { it.getString("content") }
}

internal fun JSONObject.fixtureIsExtraction() = fixtureSystem().contains(APPROVED_HISTORY_EXTRACTION)
internal fun JSONObject.fixtureGenerationData(): JSONObject {
    val messages=getJSONArray("messages")
    return JSONObject(messages.getJSONObject(messages.length()-1).getString("content"))
}
internal fun JSONObject.fixtureCompletedTurns(): JSONArray = fixtureGenerationData().getJSONArray("completedTurns")

internal fun JSONObject.fixtureReply(content: String): java.io.InputStream {
    val item = JSONObject().put("finish_reason", "stop")
    if (!optBoolean("stream")) {
        item.put("message", JSONObject().put("role", "assistant").put("content", content))
        return JSONObject().put("choices", JSONArray().put(item)).toString().byteInputStream()
    }
    item.put("delta", JSONObject().put("content", content))
    return ("data: " + JSONObject().put("choices", JSONArray().put(item)) + "\n\ndata: [DONE]\n\n").byteInputStream()
}

internal fun JSONObject.fixtureAssertExtractionRequest() {
    assertFalse("current state generation remains non-streaming",getBoolean("stream"))
    val format=getJSONObject("response_format")
    assertEquals(1,format.length())
    assertEquals("json_object",format.getString("type"))
    val system=fixtureSystem()
    assertEquals(1,system.lineSequence().count { it==APPROVED_HISTORY_EXTRACTION })
    assertEquals(1,system.lineSequence().count { it==APPROVED_HISTORY_CONTRACT })
    assertFalse(RETIRED_PLANNING_RULE in system || RETIRED_PLANNING_PROTOCOL in system || RETIRED_PLANNED_NARRATIVE in system)
    assertFalse(RETIRED_HISTORY_EXTRACTION in system || RETIRED_HISTORY_CONTRACT in system)
    assertFalse(APPROVED_SCENE_EXTRACTION in system || APPROVED_SCENE_CONTRACT in system)
    assertFalse("state generation must not ask for new prose or evidence", MAINLINE_WRITING_RULE in system || "evidence" in system)
    val data=fixtureGenerationData()
    val roles=data.getJSONArray("roles")
    for(i in 0 until roles.length()) {
        val role=roles.getJSONObject(i)
        assertTrue(role.has("target") && role.has("name") && role.has("profile"))
    }
    val turns=fixtureCompletedTurns()
    // Empty history is intentionally supported, but every provided turn is completed raw material.
    for(i in 0 until turns.length()) {
        val turn=turns.getJSONObject(i)
        assertTrue(turn.has("replyId") && turn.has("assistantReply") && turn.has("userScene") && turn.has("userSpeech"))
        assertFalse(turn.has("pending"))
        assertTrue(turn.getString("assistantReply").isNotBlank())
    }
}

internal fun JSONObject.fixtureExtractionReply(changes:JSONArray=JSONArray()):java.io.InputStream {
    fixtureAssertExtractionRequest()
    return fixtureReply(JSONObject().put("stateChanges",changes).toString())
}



// Only explicitly selected synthetic success fixtures use this helper. It does NOT
// repair actual captured model packets, invalid test packets, or production output.
// Previous tests about unrelated prose/rollback behavior retain their known values.
internal fun fixtureCompleteStateChanges(baseline: StateBaseline, overrides: JSONArray = JSONArray()): JSONArray {
    val expected = baseline.owners.flatMap { owner ->
        baseline.schema.fields.filter { it.scope == owner.scope && !it.locked }.map { owner.target to it.path }
    }.toSet()
    val explicit = linkedMapOf<Pair<String,String>, JSONObject>()
    for (index in 0 until overrides.length()) {
        val item = overrides.getJSONObject(index)
        val pair = item.getString("target") to item.getString("path")
        check(pair in expected && explicit.put(pair, item) == null) { "Fixture override is not uniquely writable: $pair" }
    }
    return JSONArray().also { out ->
        baseline.owners.forEach { owner ->
            val before = JSONObject(owner.snapshot.json)
            baseline.schema.fields.filter { it.scope == owner.scope && !it.locked }.forEach { field ->
                val pair = owner.target to field.path
                val supplied = explicit[pair]
                val value = before.stateValue(field.path)
                out.put(supplied ?: JSONObject().put("target", owner.target).put("path", field.path).also { row ->
                    val concrete = value ?: when (field.kind) {
                        StateKind.Text -> when (field.path) {
                            "/位置" -> "窗边"
                            "/穿着" -> "灰色毛衣"
                            "/身体状况" -> "健康"
                            "/情绪" -> "平静"
                            "/动作" -> "看窗外"
                            else -> "合成测试值"
                        }
                        StateKind.Number -> 0
                        StateKind.Flag -> false
                        StateKind.List -> JSONArray()
                    }
                    row.put("op", "set").put("value", concrete)
                })
            }
        }
        assertEquals(expected.size, out.length())
    }
}

internal fun fixtureCompleteExtractionText(baseline: StateBaseline, changes: JSONArray = JSONArray()): String =
    JSONObject().put("stateChanges", fixtureCompleteStateChanges(baseline, changes)).toString()

internal fun JSONObject.fixtureCompleteExtractionReply(baseline: StateBaseline,
        overrides: JSONArray = JSONArray()): java.io.InputStream {
    fixtureAssertExtractionRequest()
    return fixtureReply(fixtureCompleteExtractionText(baseline, overrides))
}

// Migration aliases for independently owned legacy regression source while it is being updated.
internal const val APPROVED_STAGE_ONE=APPROVED_HISTORY_EXTRACTION
internal const val APPROVED_STAGE_ONE_CONTRACT=APPROVED_HISTORY_CONTRACT
internal const val APPROVED_STAGE_TWO=RETIRED_PLANNED_NARRATIVE
internal fun JSONObject.fixtureIsPlan()=fixtureIsExtraction()
internal fun JSONObject.fixtureAssertPlanRequest()=fixtureAssertExtractionRequest()
internal fun JSONObject.fixturePlanReply()=fixtureExtractionReply()
