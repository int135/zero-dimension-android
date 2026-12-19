package com.example.ourworld.feature.ai

import androidx.compose.runtime.Composable
import com.example.write.ChatInputField

private const val SCENE_LABEL = "【场景与动作】\n"
private const val DIALOGUE_LABEL = "【我说】\n"
private const val LEGACY_DIALOGUE_LABEL = "【角色对话】\n"
private val dialogueLabels = listOf(DIALOGUE_LABEL, LEGACY_DIALOGUE_LABEL)
private val dialogueSeparators = dialogueLabels.map { "\n\n$it" }

// 仅转义场景里恰好与分栏标记相同的独立段落。用户发言是末栏，原样保留。
private val sceneMarker = Regex("""\n\n(\\*【(?:我说|角色对话)】)(?=\n|$)""")
private fun escapeScene(text: String) = sceneMarker.replace(text) { "\n\n\\" + it.groupValues[1] }
private fun unescapeScene(text: String) = sceneMarker.replace(text) { "\n\n" + it.groupValues[1].removePrefix("\\") }

internal data class CreativeInput(
    val split: Boolean = false,
    val scene: String = "",
    val dialogue: String = "",
) {
    val hasText: Boolean get() = scene.isNotBlank() || dialogue.isNotBlank()

    fun clearFields() = copy(scene = "", dialogue = "")

    // 两栏合为一条用户消息。单填任意一栏时，只发送该栏及其标签。
    fun message() = buildList {
        if (scene.isNotBlank()) add(SCENE_LABEL + escapeScene(scene))
        if (dialogue.isNotBlank()) add(DIALOGUE_LABEL + dialogue)
    }.joinToString("\n\n")
}

// 历史记录和撤回继续识别旧标签，不修改已保存的消息。
internal fun isSplitCreativeMessage(text: String) =
    text.startsWith(SCENE_LABEL) || dialogueLabels.any { text.startsWith(it) }

internal fun restoreCreativeInput(text: String): CreativeInput {
    dialogueLabels.firstOrNull { text.startsWith(it) }?.let { label ->
        return CreativeInput(split = true, dialogue = text.removePrefix(label))
    }
    if (!text.startsWith(SCENE_LABEL)) return CreativeInput(split = true, scene = text)
    val body = text.removePrefix(SCENE_LABEL)
    val parts = body.findAnyOf(dialogueSeparators)
        ?: return CreativeInput(split = true, scene = unescapeScene(body))
    val (index, separator) = parts
    return CreativeInput(
        split = true,
        scene = unescapeScene(body.substring(0, index)),
        dialogue = body.substring(index + separator.length),
    )
}

// 旧版普通稿和分区稿可能同时存在，不能把两轮不相关的草稿悄悄合发。
internal fun LocalAiEditor.forComposer(): LocalAiEditor = when {
    creativeInput.hasText -> copy(creativeInput = creativeInput.copy(split = true))
    else -> copy(draft = "", creativeInput = CreativeInput(split = true, dialogue = draft))
}

// 当前显示哪一项只影响编辑，发给模型时取两份草稿的同一时刻快照。
internal fun CreativeInput.edit(sceneMode: Boolean, value: String): CreativeInput {
    return if (sceneMode) copy(scene = value) else copy(dialogue = value)
}

internal fun CreativeInput.turn() = CreativeInput(
    split = true, scene = scene.ifBlank { "" }, dialogue = dialogue.ifBlank { "" },
)

@Composable
internal fun CreativeComposer(
    input: CreativeInput,
    sceneMode: Boolean,
    editable: Boolean,
    ready: Boolean,
    generating: Boolean,
    onChange: (CreativeInput) -> Unit,
    onSwitch: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    ChatInputField(
        value = if (sceneMode) input.scene else input.dialogue,
        sceneMode = sceneMode, editable = editable, canSend = ready && input.hasText,
        generating = generating, fieldTag = "creative.input", actionTag = "creative.send",
        onChange = { onChange(input.edit(sceneMode, it)) }, onSend = onSend, onStop = onStop,
        modeSwitch = com.example.write.ComposerModeSwitch(editable && !generating,
            if (sceneMode) input.dialogue.isNotBlank() else input.scene.isNotBlank(), "creative.split", onSwitch),
    )
}
