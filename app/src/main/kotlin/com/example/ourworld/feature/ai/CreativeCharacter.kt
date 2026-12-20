package com.example.ourworld.feature.ai

internal const val CREATIVE_CHARACTER_NAME_LIMIT = 40
internal const val CREATIVE_CHARACTER_PROFILE_LIMIT = 3600

internal data class CreativeCharacter(
    val id: String,
    val name: String,
    val profile: String,
    val memory: CreativeCharacterMemory = CreativeCharacterMemory(),
    val interaction: CreativeCharacterInteraction? = null,
)

/** 按场景与近期剧情优先带入角色设定，当前状态由状态模块直接注入。 */
internal fun creativeCharacterContext(
    characters: List<CreativeCharacter>,
    scene: String,
    nearby: List<CreativeMessage>,
    budget: Int,
    hasState: Boolean,
): String {
    if (characters.isEmpty()) return ""
    val guidance = "【角色设定】根据场景、对话和剧情判断出场角色、回应和叙述。" +
        if (hasState) "当前角色状态优先于旧剧情或角色设定中的过时细节。" else ""
    val names = characters.map { it.name }
    val active = mentionedNames(scene, names)
    val recent = nearby.flatMap { mentionedNames(it.text, names) }.toSet()
    val ranked = characters.map { character ->
        val priority = when {
            character.name in active -> 3
            character.name in recent -> 2
            characters.size == 1 -> 1
            else -> 0
        }
        character to priority
    }
    // 角色卡能放全时保持固定顺序，不随每轮点名而交换人设位置。
    val full = guidance + "\n" + characters.joinToString("\n") { character ->
        characterLine(character, character.profile)
    }
    if (estimateCreativeTokens(full) <= budget) return full

    // 名单放得下时先为所有姓名留位，避免前一个角色的长简介挤掉后面的名字。
    var remaining = budget - estimateCreativeTokens(guidance)
    val nameBudget = ranked.sumOf { (character, _) -> estimateCreativeTokens(characterLine(character, "")) }
    val allFit = nameBudget <= remaining
    var reserved = if (allFit) nameBudget else 0
    val order = if (allFit) ranked else ranked.sortedByDescending { it.second }
    val selected = buildList {
        for ((index, item) in order.withIndex()) {
            val (character, priority) = item
            val nameCost = estimateCreativeTokens(characterLine(character, ""))
            reserved = (reserved - nameCost).coerceAtLeast(0)
            val available = remaining - reserved - nameCost
            if (available < 0) continue
            // 两份长人设均分简介空间，不能让先出现的角色挤掉另一人的身份。
            val share = if (allFit) available / (order.size - index) else available
            val allowance = minOf(share, if (priority > 0 || characters.size <= 3) 500 else 105)
            val profile = fitCreativeText(character.profile, allowance)
            val fullLine = characterLine(character, profile)
            val line = if (estimateCreativeTokens(fullLine) <= remaining - reserved) fullLine else characterLine(character, "")
            add(line)
            remaining -= estimateCreativeTokens(line)
        }
    }
    if (selected.isEmpty()) return ""
    return guidance + "\n" + selected.joinToString("\n")
}

private fun characterLine(character: CreativeCharacter, profile: String): String = buildString {
    append("【").append(character.name).append("】")
    if (profile.isNotBlank()) appendLine().append(profile)
}

