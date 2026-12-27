package com.example.ourworld.feature.ai

import com.example.ourworld.core.data.ApiError
import com.example.ourworld.core.data.LocalModelMessage
import org.json.JSONObject


internal const val INPUT_BUDGET = 6500 // estimate, not the vocabulary of any one local model
// Bound added references/history separately from the user's current freeform text.
internal fun freeformTurnBudget(historyBudget: Int, live: String): Int = historyBudget + estimateCreativeTokens(live)
internal const val CREATIVE_SUMMARY_TOKENS = 450

// 模型会模仿上一轮的纯正文，导致遗漏状态数组。仅对发往模型的历史回复加外层格式，
// 不回放已执行过的变更，当前事实仍取自状态快照。空间不足时优先保留最近一轮的格式。
internal fun PackedTurn.withReplyFormat(budget: Int): List<LocalModelMessage> {
    var space = budget - messages.sumOf { estimateCreativeTokens(it.text) }
    val formatted = messages.toMutableList()
    for (index in messages.indices.reversed()) {
        val message = messages[index]
        if (message.role != "assistant") continue
        val wrapped = """{"reply":${JSONObject.quote(message.text)},"stateChanges":[]}"""
        val extra = estimateCreativeTokens(wrapped) - estimateCreativeTokens(message.text)
        if (extra > space) break
        formatted[index] = message.copy(text = wrapped)
        space -= extra
    }
    return formatted
}

internal fun CreativeCheckpoint.validated(boundaryExists: Boolean): CreativeCheckpoint = when {
    through == 0L && text.isBlank() -> copy(text = "")
    through <= 0L || !boundaryExists || !validStorySummary(text, CREATIVE_SUMMARY_TOKENS) -> CreativeCheckpoint()
    else -> this
}

internal data class PackedTurn(
    val messages: List<LocalModelMessage>,
    val references: List<CreativeReference>,
    val excerpted: Boolean,
    val earlyOverview: String = "",
)

private fun String.cost() = if (isBlank()) 0 else estimateCreativeTokens(this)
// Replay positively identified split turns in the same wire format as the live input.
// Legacy/ordinary text, persisted display history and assistant prose stay untouched.
private fun CreativeMessage.wireText():String =
    if (role=="user" && splitInput && isSplitCreativeMessage(text))
        restoreCreativeInput(text).let { encodeCreativeTurn(it.scene,it.dialogue) } else text

private fun List<CreativeMessage>.cost() = sumOf { estimateCreativeTokens(it.wireText()) }

// For a very long prior split turn, budget the two fields before JSON encoding. Never
// send a sliced JSON string or sacrifice the current user's input to preserve old text.
private fun CreativeMessage.packedQuestion(room:Int):String {
    val wire=wireText()
    if(estimateCreativeTokens(wire)<=room) return wire
    if(!splitInput || !isSplitCreativeMessage(text)) return memoryEvidence(text,room)
    val parts=restoreCreativeInput(text)
    val sceneCost=parts.scene.cost()
    val speechCost=parts.dialogue.cost()
    val max=maxOf(sceneCost,speechCost)
    var lo=1;var hi=max;var best=""
    while(lo<=hi) {
        val mid=(lo+hi)/2
        fun piece(s:String,cost:Int):String = if(s.isEmpty()) "" else if(cost<=mid) s else
            memoryEvidence(s,mid).ifBlank { "…" }
        val candidate=encodeCreativeTurn(piece(parts.scene,sceneCost),piece(parts.dialogue,speechCost))
        if(estimateCreativeTokens(candidate)<=room) { best=candidate;lo=mid+1 } else hi=mid-1
    }
    return best
}

// Redistribute unused space from a short question to the answer (and vice versa).
private fun fitLastTurn(turn: List<CreativeMessage>, budget: Int): List<CreativeMessage> {
    if (turn.isEmpty() || budget < 48) return emptyList()
    val question = turn.first()
    val answer = turn.last()
    val spare = (budget * 2 / 3 - answer.text.cost()).coerceAtLeast(0)
    val input = question.packedQuestion(budget / 3 + spare)
    val reply = memoryEvidence(answer.text, budget - estimateCreativeTokens(input))
    if (input.isBlank() || reply.isBlank()) return emptyList()
    return listOf(question.copy(text = input,splitInput=false), answer.copy(text = reply))
}

// The checkpoint may advance by just one batch, or not at all if inference failed.
// Never persist a guessed summary. Carry forward a bounded, attributed slice instead.
private fun bridgeEvidence(omitted: List<CreativeMessage>, query: String, budget: Int): String {
    val end = omitted.lastOrNull() ?: return ""
    if (budget < 60) return ""
    val ending = "最近一段结尾：" + fitCreativeText(end.text, minOf(138, budget - 16), keepEnd = true)
    val remaining = budget - estimateCreativeTokens(ending) - 16
    if (remaining < 60 || omitted.size < 3) return ending
    val terms = creativeSearchTerms(query)
    val ranked = omitted.dropLast(1).takeLast(24).asReversed().sortedByDescending { message ->
        val lower = message.text.lowercase()
        terms.count { it in lower }
    }
    // Never detach an excerpt from its speaker, even if it is not the first sentence.
    var room = remaining
    val pieces = ranked.mapNotNull { message ->
        if (room < 32) return@mapNotNull null
        val role = if (message.role == "user") "用户" else "正文"
        val text = creativeExcerpt(message.text, terms, minOf(94, room - 8))
        if (text.isBlank()) return@mapNotNull null
        val line = "$role：$text"
        room -= estimateCreativeTokens(line) + 1
        message.id to line
    }.sortedBy { it.first }.joinToString("\n") { it.second }
    return if (pieces.isEmpty()) ending else "较早摘录（不连续）：\n$pieces\n$ending"
}

/**
 * One final budget after context notes, cross-chapter data and state
 * have been rendered. Never silently trim the live request, schema or snapshot.
 */
internal fun packCreativeTurn(
    before: String,
    after: String,
    live: String,
    history: List<CreativeMessage>,
    checkpoint: CreativeCheckpoint,
    candidates: List<CreativeReference>,
    query: String,
    budget: Int = INPUT_BUDGET,
): PackedTurn {
    val pending = creativeTurns(history.filter { it.id > checkpoint.through })
    val eligible = pending.flatten()
    val required = (before + "\n" + after).trimEnd()
    val available = budget - estimateCreativeTokens(live) - required.cost() - 12
    if (available < 0 || pending.isNotEmpty() && available < 54) {
        throw ApiError(422, "当前输入和设定过长，无法保留上一轮，请精简后重试。")
    }
    val summary = if (checkpoint.text.isBlank() || available < 220) "" else
        memoryEvidence(checkpoint.text, minOf(CREATIVE_SUMMARY_TOKENS, available / 4))
    val summaryPart = if (summary.isEmpty()) "" else "本会话早期摘要：\n$summary\n"
    val free = available - summaryPart.cost()
    val two = pending.takeLast(2).sumOf { it.cost() }
    val last = pending.lastOrNull()?.cost() ?: 0
    val preserve = when {
        two <= free -> two
        last <= free -> last
        else -> free * 3 / 4
    }
    val refs = mutableListOf<CreativeReference>()
    var remaining = free
    for (candidate in candidates) {
        val cost = estimateCreativeTokens(candidate.text()) + if (refs.isEmpty()) 16 else 1
        if (cost > remaining - preserve) continue
        refs += candidate
        remaining -= cost
    }
    val bridgeReserve = if (recentCreativeTurns(eligible, remaining) { estimateCreativeTokens(it.wireText()) }.size < eligible.size && pending.size > 1) {
        minOf(360, remaining / 5, remaining - preserve).coerceAtLeast(0)
    } else 0
    val window = remaining - bridgeReserve
    val recent = recentCreativeTurns(eligible, window) { estimateCreativeTokens(it.wireText()) }.ifEmpty {
        fitLastTurn(pending.lastOrNull().orEmpty(), window)
    }
    if (pending.isNotEmpty() && recent.isEmpty()) {
        throw ApiError(422, "本轮无法保留最近的对话，请减少设定或缩短输入。")
    }
    val first = recent.firstOrNull()?.id ?: Long.MAX_VALUE
    // Search ran against a conservative window. Reclaimed space may now include the full turn.
    refs.removeAll { it.messageId != null && it.messageId >= first }
    val omitted = eligible.takeWhile { it.id < first }
    val bridge = bridgeEvidence(omitted, query, minOf(400, remaining - recent.cost() - 14))
    val context = buildString {
        if (before.isNotBlank()) appendLine(before.trimEnd())
        append(summaryPart)
        if (bridge.isNotEmpty()) appendLine("未归纳的历史节选：").appendLine(bridge)
        if (refs.isNotEmpty()) appendLine("本副本相关历史片段：").appendLine(refs.joinToString("\n") { it.text() })
        if (after.isNotBlank()) append(after)
    }.trimEnd()
    val messages = buildList {
        if (context.isNotBlank()) add(LocalModelMessage("system", context))
        recent.forEach { add(LocalModelMessage(it.role, it.wireText())) }
        add(LocalModelMessage("user", live))
    }
    if (messages.sumOf { estimateCreativeTokens(it.text) } > budget) {
        throw ApiError(422, "本轮上下文超过本机预算，请精简设定或消息。")
    }
    return PackedTurn(messages, refs, omitted.isNotEmpty() || recent != eligible.takeLast(recent.size), summary)
}

/** Mainline prose only: use the default layout unless the author specifies another. */
internal fun packCreativeChatTurn(
    before: String,
    sceneRule: String,
    ending: String,
    turn: CreativeTurnEnvelope,
    state: String,
    history: List<CreativeMessage>,
    checkpoint: CreativeCheckpoint,
    candidates: List<CreativeReference>,
    query: String,
    budget: Int = INPUT_BUDGET,
): PackedTurn {
    val notes = listOf(sceneRule, ending, turn.guidance, turn.narration, DEFAULT_PROSE_LAYOUT, state).filter(String::isNotBlank).joinToString("\n")
    return packCreativeTurn(before, notes, turn.content, history, checkpoint, candidates, query, budget)
}
