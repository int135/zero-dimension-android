package com.example.ourworld.feature.ai

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

private val unchangedSummary = Regex(
    """(?i)^(?:(?:本轮|这轮|当前)\s*)?(?:角色状态|状态)?\s*(?:(?:无|没有|未|尚无)(?:发生|发现|确认|出现)?(?:任何|明显|可确认的|明确的?|新的|可记录的)*(?:角色)?(?:状态)?(?:变化|变动|新信息|更新)|没有(?:需要|可)更新的(?:角色)?状态|无需更新|保持原状|no\s+(?:confirmed\s+)?changes?)[。.!！\s]*$""",
)
private val unusableSummary = Regex("""^(?:抱歉|对不起|资料不足|信息不足|(?:仅凭这些资料)?(?:无法|不能|未能)(?:确认|判断|总结|提取|识别|读取|解析|确定))""")
private val snapshotHeading = Regex("""^\s*#{0,6}\s*(?:【(?:当前状态|角色状态|状态概述|角色记忆)】\s*[：:]?|(?:当前状态|角色状态|状态概述|角色记忆)\s*[：:])\s*""")
private val roleHeading = Regex("""^(?:【([^】]+)】|\[([^\]]+)\]|([^：:]{1,40})[：:])\s*[：:]?\s*(.*)$""")
private val patchHeading = Regex("""^(?:#\d+\s*(?:→|->)|(?:新增|添加|删除|移除)\s*(?:事项|字段|要素|#\d+|[^：:]{0,24}[：:]))""")
private val evidenceHeading = Regex("""^(?:原文|原话|引用|证据|台词|正文)[：:]""")
private val unchangedSuffix = Regex("""[，,。；;]\s*(?:沿用|保留)(?:上一版|原有|已有|原)(?:当前)?(?:状态|概述)?[。.!！\s]*$""")
private val snapshotKeys = listOf("snapshot", "summary", "content", "current_state", "state", "当前状态", "状态概述")

internal fun isUsableCharacterSummary(text: String): Boolean =
    text.isNotBlank() && !unusableSummary.containsMatchIn(text) && !isUnchangedSnapshot(text)

private fun isUnchangedSnapshot(text: String): Boolean =
    unchangedSummary.matches(text.trim().trim('「', '」', '“', '”', '"').replace(unchangedSuffix, ""))

internal data class CharacterSnapshotResult(
    val changes: List<CharacterMemoryChange>,
    val pending: Set<String>,
)

// 每个已确认的角色最多写一份完整概述。返回文字绝不会变成框架定义。
internal fun parseCharacterSnapshots(
    raw: String,
    characters: List<CreativeCharacter>,
    knownNames: List<String>,
    input: String,
    reply: String,
): CharacterSnapshotResult {
    val text = stripMemoryFence(raw.trim()).removePrefix("<character_memory>")
        .removeSuffix("</character_memory>").trim().replaceFirst(snapshotHeading, "")
    if (isUnchangedSnapshot(text)) return CharacterSnapshotResult(emptyList(), emptySet())
    val named = knownNames.associateBy(String::lowercase)
    val paragraphs = if (text.startsWith('{') || text.startsWith('[') && !text.lineSequence().first().let {
            val label = roleHeading.matchEntire(it)?.groupValues?.get(2)
            label?.lowercase() in named
        }) {
        jsonSnapshots(text, named, characters.singleOrNull()?.name)
    } else {
        val result = linkedMapOf<String, StringBuilder>()
        var owner = characters.singleOrNull()?.name
        for (line in text.lineSequence()) {
            val heading = roleHeading.matchEntire(line.trim())
            val label = heading?.groupValues?.drop(1)?.take(3)?.firstOrNull(String::isNotBlank)?.trim()?.lowercase()
            val role = named[label]
            if (role != null) owner = role
            val content = if (role == null) line else heading?.groupValues?.get(4).orEmpty()
            if (content.isNotBlank()) owner?.let { result.getOrPut(it) { StringBuilder() }.appendLine(content) }
        }
        result.mapValues { it.value.toString() }
    }
    val sources = listOf(input, reply).map(::comparisonText)
    val pending = mutableSetOf<String>()
    val changes = characters.mapNotNull { role ->
        val snapshot = paragraphs[role.name]?.trim()?.replaceFirst(snapshotHeading, "").orEmpty()
        if (isUnchangedSnapshot(snapshot)) return@mapNotNull null
        val plain = comparisonText(snapshot)
        // 长段原句、字段操作和无法确认的说明不覆盖上一版。简短事实可以与剧情措辞相同。
        if (!isUsableCharacterSummary(snapshot) || plain.isEmpty() ||
            snapshot.lineSequence().any { patchHeading.containsMatchIn(it.trim()) || evidenceHeading.containsMatchIn(it.trim()) } ||
            (plain.length >= 36 && sources.any { plain in it })) {
            pending.add(role.id)
            return@mapNotNull null
        }
        val updated = role.memory.withSnapshot(snapshot)
        if (updated == role.memory) null else CharacterMemoryChange(role.id, role.memory, updated)
    }
    return CharacterSnapshotResult(changes, pending)
}

private fun comparisonText(text: String): String = text.filter(Char::isLetterOrDigit).lowercase()

// 兼容模型用常见 JSON 外壳包裹概述的情况。只读取概述文本与现有角色名。
private fun jsonSnapshots(text: String, names: Map<String, String>, singleName: String?): Map<String, String> {
    val root = runCatching {
        val reader = JSONTokener(text)
        reader.nextValue().takeIf { reader.nextClean() == '\u0000' }
    }.getOrNull()
    val rows = when (root) {
        is JSONObject -> root.optJSONArray("updates") ?: JSONArray().put(root)
        is JSONArray -> root
        else -> return emptyMap()
    }
    return buildMap {
        for (index in 0 until minOf(rows.length(), 16)) {
            val row = rows.optJSONObject(index) ?: continue
            val name = listOf("name", "character", "角色", "角色名").firstNotNullOfOrNull {
                (row.opt(it) as? String)?.trim()?.lowercase()
            }
            val role = if (name == null) singleName else names[name]
            val snapshot = snapshotKeys.firstNotNullOfOrNull { row.opt(it) as? String }
            if (role != null && snapshot != null) put(role, snapshot)
            for (key in row.keys()) {
                val mapped = names[key.trim().lowercase()] ?: continue
                val value = row.opt(key) as? String ?: continue
                put(mapped, value)
            }
        }
    }
}
