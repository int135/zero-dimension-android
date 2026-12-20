package com.example.ourworld.feature.ai

internal data class CreativeCharacterInteraction(
    val replyId: Long,
    val thread: AiThread,
    val input: String,
    val reply: String,
)

// 明确提到的角色都可关联当前轮。名字省略时，只延续能确定的单个角色。
internal fun interactionParticipants(
    cards: List<CreativeCharacter>,
    input: String,
    output: CharSequence,
    nearby: List<CreativeMessage>,
    thread: String?,
    recall: Boolean,
): Set<String> {
    val names = cards.map { it.name }
    val active = mentionedNames(input, names) + mentionedNames(output, names)
    val named = cards.filter { it.name in active }
    if (named.isNotEmpty()) return named.mapTo(mutableSetOf()) { it.id }
    cards.singleOrNull()?.let { return setOf(it.id) }
    val mentioned = nearby.asReversed().asSequence().filter { it.complete }
        .map { message -> mentionedNames(message.text, names).let { matches -> cards.filter { it.name in matches } } }
        .firstOrNull { it.isNotEmpty() }
    if (mentioned != null) return mentioned.singleOrNull()?.let { setOf(it.id) }.orEmpty()
    val recent = cards.mapNotNull { role -> role.interactionIn(thread, recall)?.let { role.id to it.replyId } }
    val latest = recent.maxOfOrNull { it.second } ?: return emptySet()
    return recent.singleOrNull { it.second == latest }?.let { setOf(it.first) }.orEmpty()
}

internal fun recentCharacterInteractionContext(
    cards: List<CreativeCharacter>,
    question: String,
    thread: String?,
    recall: Boolean,
    nearby: List<CreativeMessage>,
    budget: Int,
): String {
    val alreadyIncluded = nearby.mapTo(mutableSetOf()) { it.id }
    val available = cards.mapNotNull { role ->
        role.interactionIn(thread, recall)?.takeUnless { it.replyId in alreadyIncluded }?.let { role to it }
    }
    val names = mentionedNames(question, cards.map { it.name })
    val mentioned = available.filter { (role, _) -> role.name in names }
    val evidence = mentioned.ifEmpty { available.sortedByDescending { it.second.replyId }.take(1) }
        .distinctBy { it.second.replyId }.take(2)
    val heading = "【角色最近互动】以下是剧情原文片段，保持已确认的人物和情节。"
    val perTurn = (budget - estimateCreativeTokens(heading)) / evidence.size.coerceAtLeast(1)
    val excerpts = evidence.mapNotNull { (role, turn) ->
        // 同一轮可能包含多人。明确这是相关片段，不给整段正文指定单一发言人。
        val source = "《" + fitCreativeText(turn.thread.title, 24) + "》与" + role.name + "有关的片段："
        val availableTokens = perTurn - estimateCreativeTokens(source)
        if (availableTokens < 45) return@mapNotNull null
        val user = fitCreativeText(turn.input, availableTokens / 3)
        val reply = fitCreativeText(turn.reply, availableTokens * 2 / 3, keepEnd = true)
        source + "\n用户：" + user + "\n正文：" + reply
    }
    return if (excerpts.isEmpty()) "" else heading + "\n" + excerpts.joinToString("\n")
}

private fun CreativeCharacter.interactionIn(thread: String?, recall: Boolean) =
    interaction?.takeIf { recall || it.thread.id == thread }

