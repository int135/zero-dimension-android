package com.example.ourworld.feature.ai

internal enum class CreativeRuleMatch(val label: String) {
    Exact("整句"),
    Keywords("关键词"),
}

internal enum class CreativeMemoryOperation(val label: String, val section: CharacterSummarySection? = null) {
    Auto("按动作词判断"),
    Wear("穿戴衣物"),
    Remove("取下衣物"),
    Change("更换衣物"),
    State("更新角色状态", CharacterSummarySection.State),
    Action("记录动作", CharacterSummarySection.Action),
    Event("记录事件", CharacterSummarySection.Event),
}

internal data class CreativeMemoryRule(
    val id: String,
    val characterId: String,
    val trigger: String = "",
    val operation: CreativeMemoryOperation = CreativeMemoryOperation.Wear,
    val topic: String = "",
    val value: String = "",
    val enabled: Boolean = true,
    val match: CreativeRuleMatch = CreativeRuleMatch.Exact,
    val clothingWords: String = "",
) {
    private val fact get() = if (topic.isBlank()) value else "$topic：$value"
    val triggerLabel get() = if (match == CreativeRuleMatch.Keywords) "$trigger + $clothingWords" else trigger

    fun operationFor(item: WardrobeKeywordHit?): CreativeMemoryOperation? =
        if (operation == CreativeMemoryOperation.Auto) item?.let { wardrobeOperation(it.actionWord) } else operation

    // 只按用户定义的动作和目标写入，角色归属由副本内的 ID 决定。
    fun update(character: CreativeCharacter, frame: List<CharacterMemoryField>, item: WardrobeKeywordHit? = null): SceneMemoryUpdate? {
        val section = operation.section
        return if (section == null) {
            val clothingOperation = operationFor(item) ?: return null
            sceneClothingUpdate(character, frame, item?.garment ?: value, clothingOperation, custom = true, keyword = item)
        } else {
            SceneMemoryUpdate(character) { memory ->
                memory.withStateValue(CreativeStateEntry(memory.nextStateId, topic.ifBlank { section.title }, value, section))
            }
        }
    }

    fun describe(character: CreativeCharacter, item: WardrobeKeywordHit? = null): String =
        "本轮按用户设定的场景规则推进。${character.name}，${operationFor(item)?.label}「${item?.garment ?: fact}」。"
}

private val ruleSpacing = Regex("""\s+""")
private val keywordSeparator = Regex("""[、，,；;\s]+""")

internal fun ruleScene(text: String): String =
    text.trim().trimEnd('。', '！', '!', ' ').replace(ruleSpacing, " ")

internal fun ruleKeywords(text: String): List<String> =
    text.trim().split(keywordSeparator).filter(String::isNotBlank).distinct().sorted()

internal data class WardrobeKeywordHit(
    val actionWord: String,
    val garment: String,
    val itemWord: String,
    val previousGarment: String? = null,
    val previousItemWord: String? = null,
) {
    val specificity get() = itemWord.length * 100 + actionWord.length
}
internal data class MatchedWardrobeRule(val rule: CreativeMemoryRule, val character: CreativeCharacter, val item: WardrobeKeywordHit)

private const val verbEnding = "(?:下来|起来|上|下|好|掉|去|成|了|着)?"
private const val itemMeasure = "(?:(?:一|这|那)?[件套条双顶])?"
private const val itemModifier = "(?:(?:深|浅|亮|暗)?(?:黑|白|红|蓝|黄|绿|灰|粉|紫|棕|橙|褐)(?:色)?(?:的)?|新买的|新的|旧的|薄款|厚款|薄|厚|宽松|针织|羊毛|羊绒){0,4}?"
private val tentativeAction = Regex("""^(?:如果|假如|要是|要不要|想|打算|准备|不|没|别)""")

private fun alternatives(words: List<String>): String = words.sortedByDescending(String::length)
    .joinToString("|", transform = Regex::escape)

internal class WardrobeWords(actions: List<String>, items: List<String>) {
    private val verb = "(${alternatives(actions)})$verbEnding"
    private val garment = "($itemModifier(${alternatives(items)}))"
    private val direct = Regex("""$verb\s*$itemMeasure\s*$garment""")
    private val inverted = Regex("""把\s*$itemMeasure\s*$garment\s*$verb""")
    private val replacing = Regex("""把\s*$itemMeasure\s*$garment\s*$verb\s*$itemMeasure\s*$garment""")

    fun match(action: String, operation: (WardrobeKeywordHit) -> CreativeMemoryOperation?): WardrobeKeywordHit? {
        if (tentativeAction.containsMatchIn(action)) return null
        direct.matchEntire(action)?.let {
            val (actionWord, value, item) = it.destructured
            return WardrobeKeywordHit(actionWord, value, item)
        }
        // 宾语前置的“把红毛衣脱掉”也属于同一个衣物动作。
        inverted.matchEntire(action)?.let {
            val (value, item, actionWord) = it.destructured
            return WardrobeKeywordHit(actionWord, value, item)
        }
        val change = replacing.matchEntire(action) ?: return null
        val (previous, previousWord, actionWord, value, item) = change.destructured
        val hit = WardrobeKeywordHit(actionWord, value, item, previous, previousWord)
        return hit.takeIf { operation(it) == CreativeMemoryOperation.Change }
    }
}

internal fun findWardrobeKeywordRule(
    rules: List<CreativeMemoryRule>,
    scene: String,
    characters: List<CreativeCharacter>,
    nearby: List<CreativeMessage>,
): MatchedWardrobeRule? {
    val input = wardrobeScene(scene, characters)
    val byId = characters.associateBy { it.id }
    val candidates = rules.mapNotNull { rule ->
        val character = byId[rule.characterId] ?: return@mapNotNull null
        if (input.character != null && character.id != input.character.id) return@mapNotNull null
        val verbs = ruleKeywords(rule.trigger)
        val items = ruleKeywords(rule.clothingWords)
        if (verbs.isEmpty() || items.isEmpty()) return@mapNotNull null
        val item = WardrobeWords(verbs, items).match(input.action, rule::operationFor) ?: return@mapNotNull null
        MatchedWardrobeRule(rule, character, item)
    }
    val recent = if (input.character == null) lastNamedCharacter(characters, nearby) else null
    val preferred = candidates.filter { it.character.id == recent?.id }.ifEmpty { candidates }
    val best = preferred.maxOfOrNull { it.item.specificity } ?: return null
    // 两条同样明确却指向不同角色或操作的规则不自动落库。
    return preferred.filter { it.item.specificity == best }
        .distinctBy { Triple(it.character.id, it.rule.operationFor(it.item), it.item) }.singleOrNull()
}
