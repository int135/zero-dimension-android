package com.example.ourworld.feature.ai

internal enum class CharacterSummarySection(val title: String) {
    Clothing("衣物"),
    State("角色状态"),
    Action("动作"),
    Event("事件"),
}

internal val clothingLabels = setOf("衣物", "穿搭", "穿着", "衣着", "服装", "服饰", "当前穿搭", "当前穿着", "当前衣着", "当前服装")
private val actionLabels = setOf("动作", "当前动作", "最近动作", "已做事项")
private val eventLabels = setOf("事件", "重要事件", "剧情事件", "剧情日期")
private val stateLabels = setOf("角色状态", "状态", "当前状态")
private val preservedLegacyLabels = setOf("已做事项", "剧情日期")
private val sectionBracket = Regex("""^(?:【([^】]+)】|\[([^\]]+)\])\s*[：:]?\s*(.*)$""")
private val sentenceBoundary = Regex("""(?<=[。！？；!?;])\s*|(?<=\.)\s+""")
private val titlePrefix = Regex("""^([^、，,。！？；;：:\n]{1,24})[：:]""")
private val colonSpacing = Regex("""\s*[：:]\s*""")

internal data class CharacterSummaryEntry(val section: CharacterSummarySection, val text: String) {
    val line get() = if (section == CharacterSummarySection.State) text else section.title + "：" + text
    val label get() = titlePrefix.find(text)?.groupValues?.get(1)?.trim()?.lowercase()
    val slot get() = if (section == CharacterSummarySection.Clothing) section to "" else label?.let { section to topic(it) }
    val value get() = text.substring(titlePrefix.find(text)?.range?.last?.plus(1) ?: 0).trim()
    val key get() = section to text.trimEnd('。', '！', '？', '；', '.', '!', '?', ';', ' ')
        .replace(colonSpacing, ":").lowercase()
    val manualKey get() = section.title + "：" + key.second
}

// 每个角色独立分配编号。标题、值或显示顺序变动时，条目身份仍由编号决定。
internal data class CreativeStateEntry(
    val id: Int,
    val title: String,
    val value: String,
    val section: CharacterSummarySection = CharacterSummarySection.State,
    val manual: Boolean = false,
    val topic: String = title,
    val cleared: Boolean = false,
) {
    val fact get() = CharacterSummaryEntry(section, when {
        title.isBlank() || section == CharacterSummarySection.Clothing || title == section.title -> value
        else -> "$title：$value"
    })
    val slot get() = stateSlot(section, topic)
    val titleSlot get() = stateSlot(section, title)
    val line get() = fact.line
}

private fun stateSlot(section: CharacterSummarySection, title: String): Pair<CharacterSummarySection, String>? = when {
    section == CharacterSummarySection.Clothing || title == section.title -> section to ""
    title.isNotBlank() -> section to topic(title.trim().lowercase())
    else -> null
}

internal fun CreativeStateEntry.matchesSlot(proposed: CreativeStateEntry): Boolean =
    proposed.slot != null && (slot == proposed.slot || titleSlot == proposed.slot)

internal fun stateEntry(id: Int, title: String, value: String): CreativeStateEntry =
    if (title in clothingLabels) CreativeStateEntry(id, "衣物", value, CharacterSummarySection.Clothing)
    else CreativeStateEntry(id, title, value)

private fun topic(label: String): String = when (label) {
    "身体", "健康状态" -> "身体状态"
    "当前地点", "所在位置", "地点" -> "位置"
    "表情" -> "神态"
    "关系", "好感" -> "关系与好感"
    "携带物品", "持有物品" -> "随身物品"
    else -> label
}

internal fun summarySection(label: String): CharacterSummarySection? = when (label.trim()) {
    in clothingLabels -> CharacterSummarySection.Clothing
    in actionLabels -> CharacterSummarySection.Action
    in eventLabels -> CharacterSummarySection.Event
    in stateLabels -> CharacterSummarySection.State
    else -> null
}

// 接受分类标题、同一行填写的结果和原先的穿搭等别名。旧的无类目记录归入角色状态。
internal fun summarySectionHeader(line: String): Pair<CharacterSummarySection, String>? {
    val bracket = sectionBracket.matchEntire(line)
    if (bracket != null) {
        val label = bracket.groupValues[1].ifEmpty { bracket.groupValues[2] }
        return summarySection(label)?.let { it to bracket.groupValues[3].trim() }
    }
    val separator = line.indexOfAny(charArrayOf('：', ':'))
    val label = if (separator < 0) line else line.take(separator)
    val section = summarySection(label) ?: return null
    // 保留旧要素标题，更新同名子项时仍可准确匹配。
    val content = when {
        separator < 0 -> ""
        label.trim() in preservedLegacyLabels -> line
        else -> line.substring(separator + 1).trim()
    }
    return section to content
}

internal fun summaryEntries(summary: String): List<CharacterSummaryEntry> = buildList {
    var block = CharacterSummarySection.State
    for (raw in summary.lineSequence()) {
        val line = raw.trim()
        val header = summarySectionHeader(line)
        if (header != null && header.second.isEmpty()) block = header.first
        val section = header?.first ?: block
        val body = header?.second ?: line
        val facts = if (section == CharacterSummarySection.Clothing) sequenceOf(body) else sentenceBoundary.splitToSequence(body)
        facts.map(String::trim).filter(String::isNotEmpty).forEach { add(CharacterSummaryEntry(section, it)) }
    }
}


