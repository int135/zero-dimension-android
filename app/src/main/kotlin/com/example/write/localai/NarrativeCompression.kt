package com.example.write.localai

import com.example.ourworld.feature.ai.creativeSearchTerms

/**
 * Extractive, not generative: copied spans are always in source order. Never save this
 * temporary selection as a new summary, or use an outline as evidence of an event.
 */
private data class Passage(val offset: Int, val value: String, val score: Int)

private val turningPoints = Regex("约定|答应|承诺|线索|秘密|其实|原来|真名|身份|只剩|交给|藏在|失去|失踪|受伤|必须|不能|绝不|再也|如果|之前|直到|终于|仍未|尚未|记住|换上|脱下|归还|改名|决定|放弃|死亡|[零一二三四五六七八九十百0-9]+[月日年天时点次枚封把]")
private const val BREAKS = "。！？；.!?;\n\r"
private const val CLOSERS = "”’」』）】\""

internal fun earlierPassages(text: String, query: String, limit: Int): String {
    if (limit < 30 || text.isBlank()) return ""
    // Ignore padding from a repeated chapter ending, not genuine names like “思思”.
    val terms = creativeSearchTerms(query).filterNot { it.length == 2 && it[0] == it[1] && it.repeat(3) in query }
    val picks = mutableListOf<Passage>()
    // A fixed shortlist bounds memory even for a 250k-character manuscript.
    var start = 0
    val width = minOf(148, limit)
    while (start < text.length) {
        val stop = minOf(text.length, start + width)
        var end = start
        while (end < stop && text[end] !in BREAKS) end++
        if (end < stop) end++
        while (end < stop && text[end] in CLOSERS) end++
        if (end in 1 until text.length && text[end].isLowSurrogate()) end--
        val line = text.substring(start, end).trim()
        val offset = start
        start = end
        if (line.length < 3 || line.all { it == line.first() }) continue
        val lower = line.lowercase()
        val hits = terms.count { it in lower }
        val score = hits * 6 + (if (turningPoints.containsMatchIn(line)) 4 else 0) +
            (if (line.last() in BREAKS || line.last() in CLOSERS) (if (offset == 0) 3 else 1) else 0)
        if (score == 0 || picks.size == 24 && score < picks.last().score) continue
        if (picks.any { it.value == line }) continue
        val insert = picks.indexOfFirst { it.score <= score }
        if (insert < 0) picks += Passage(offset, line, score)
        else picks.add(insert, Passage(offset, line, score))
        if (picks.size > 24) picks.removeAt(picks.lastIndex)
    }
    var left = limit
    val chosen = picks.filter {
        val size = it.value.length + if (left == limit) 0 else 3
        if (size <= left) { left -= size; true } else false
    }
    return chosen.sortedBy { it.offset }.joinToString("\n…\n") { it.value }
}

internal fun String.safeTail(limit: Int) = takeLast(limit).dropWhile { it.isLowSurrogate() }
internal fun String.safeHead(limit: Int) = take(limit).dropLastWhile { it.isHighSurrogate() }

internal fun manuscriptScope(mode: WritingMode, text: String, instruction: String, background: String): String {
    if (text.length <= 3500) return text
    require(mode == WritingMode.CONTINUE || mode == WritingMode.OUTLINE)
    val outline = mode == WritingMode.OUTLINE
    val intro = if (outline) text.safeHead(500) else ""
    val tail = text.safeTail(if (outline) 2000 else 2500)
    val query = listOf(instruction, background.substringAfterLast("本章提纲：", ""), tail.safeTail(180))
        .joinToString("\n") { part ->
            creativeSearchTerms(part).filterNot { it.length == 2 && it[0] == it[1] && it.repeat(3) in part }
                .take(7).joinToString(" ")
        }
    val early = text.substring(intro.length, text.length - tail.length)
    val passages = earlierPassages(early, query, 900)
    if (passages.isEmpty() && !outline) return "（仅提供本章末段）\n" + text.safeTail(3500)
    return buildString {
        if (intro.isNotEmpty()) appendLine("【章首原文】").appendLine(intro)
        if (passages.isNotEmpty()) appendLine("【前段摘录 · 按原序，不连续】").appendLine(passages)
        appendLine(if (outline) "【章末连续原文】" else "【章末连续原文 · 从末句接续】")
        append(tail)
    }
}
