package com.example.ourworld.feature.ai.state

import java.text.Normalizer

private val speculative = Regex(
    """如果|假如|要是|假设|设想|打算|想要|计划|(?:准备|想|将要|正要|还没|没有|并未|并没有)(?:吃|喝|尝|穿|换|戴|去|移动|拿|摘|脱|走|前往|离开|抵达|受伤|进入)|尚未|还没|没吃|没喝|差点|要不要|回忆起|想起当时|梦见|幻想|[？?]|\b(?:if|might|would|plans? to|going to|imagines?|dream(?:ed|t|s)?|remembers?|not yet)\b""",
    RegexOption.IGNORE_CASE,
)
private val evidenceBoundary = Regex("""(?:[。！？!?；;\r\n]+|\.(?=\s|$))[”’」』"]*""")
private val quotedDialogue = Regex("""^(（[^（）]+）|\([^()]+\))\s*(?=[“「『"])""")

// 保留问号等句末标记，避免一句提问否掉前面已经完成的动作。
internal fun stateEvidenceFragments(source: String): List<String> = buildList {
    fun addFragment(text: String) {
        val sentence = text.trim()
        if (sentence.isEmpty()) return
        val action = quotedDialogue.find(sentence)
        if (action != null) {
            add(action.groupValues[1])
            add(sentence.substring(action.range.last + 1))
        } else add(sentence)
    }
    var start = 0
    for (boundary in evidenceBoundary.findAll(source)) {
        val end = boundary.range.last + 1
        addFragment(source.substring(start, end))
        start = end
    }
    addFragment(source.substring(start))
}

internal fun isConfirmedStateFragment(text: String): Boolean =
    text.any(Char::isLetterOrDigit) && !speculative.containsMatchIn(text)

// 一轮只建立一份证据索引，多个角色/字段复用。不能跨越未确认片段拼接证据。
internal class StateEvidence(vararg sources: String) {
    private val passages = sources.flatMap { story ->
        stateEvidenceFragments(story).asSequence().chunkConfirmed().map(::evidenceKey).toList()
    }

    fun contains(evidence: String): Boolean {
        val quote = evidenceKey(evidence)
        return quote.any(Char::isLetterOrDigit) && passages.any { it.contains(quote) }
    }
}

private fun Sequence<String>.chunkConfirmed(): Sequence<String> = sequence {
    val passage = StringBuilder()
    for (fragment in this@chunkConfirmed) {
        if (isConfirmedStateFragment(fragment)) passage.append(fragment) else {
            if (passage.isNotEmpty()) yield(passage.toString())
            passage.clear()
        }
    }
    if (passage.isNotEmpty()) yield(passage.toString())
}

private fun evidenceKey(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
    .filterNot { it.isWhitespace() || it in "\"“”‘’「」『』" }
    .trimEnd('。', '.', '!', ';')
