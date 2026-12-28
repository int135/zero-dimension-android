package com.example.ourworld.feature.ai

internal const val CREATIVE_CHARACTER_NAME_LIMIT = 40
internal const val CREATIVE_CHARACTER_PROFILE_LIMIT = 600

/** Count every Unicode code point, including punctuation and whitespace, rather than UTF-16 units or tokens. */
internal fun characterProfileLength(text: String): Int = text.codePointCount(0, text.length)

internal fun requireCharacterProfileFits(text: String, name: String) {
    if (characterProfileLength(text) > CREATIVE_CHARACTER_PROFILE_LIMIT)
        throw com.example.ourworld.core.data.ApiError(422, "「$name」的角色设定超过 600 字，请精简后保存")
}

internal data class CreativeCharacter(
    val id: String,
    val name: String,
    val profile: String,
    val memory: CreativeCharacterMemory = CreativeCharacterMemory(),
    val interaction: CreativeCharacterInteraction? = null,
)

/** 按场景与近期剧情优先带入角色设定，当前状态由状态模块直接注入。 */
internal fun creativeCharacterSections(
    characters: List<CreativeCharacter>,
    scene: String,
    nearby: List<CreativeMessage>,
    budget: Int,
    hasState: Boolean,
): CreativePromptSections {
    if (characters.isEmpty()) return CreativePromptSections()
    val rule = "根据场景、对话和剧情判断出场角色、回应和叙述。" +
        if (hasState) "当前角色状态优先于旧剧情或角色设定中的过时细节。" else ""
    val guidance = "【角色设定】$rule"
    fun sections(lines: String) = CreativePromptSections("$guidance\n$lines", rule, "【角色设定】\n$lines")
    return sections(characters.joinToString("\n") { character -> characterLine(character, character.profile) })
}

internal fun creativeCharacterContext(
    characters: List<CreativeCharacter>, scene: String, nearby: List<CreativeMessage>, budget: Int, hasState: Boolean,
): String = creativeCharacterSections(characters, scene, nearby, budget, hasState).legacy

private fun characterLine(character: CreativeCharacter, profile: String): String = buildString {
    append("【").append(character.name).append("】")
    if (profile.isNotBlank()) appendLine().append(profile)
}

