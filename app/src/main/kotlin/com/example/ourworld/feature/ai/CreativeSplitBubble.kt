package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.example.write.translation.SelectableBody
import com.example.write.translation.TurnCommand
import com.example.write.writeBodyStyle

internal data class CreativeBubbleField(val key: String, val title: String, val text: String)

// Never infer mode from arbitrary typed text: old rows lacking provenance stay literal.
// The persistence decoder also removes the escaping of a user's literal delimiter.
internal fun AiMessage.creativeBubbleFields(): List<CreativeBubbleField> {
    if (role != "user" || splitInput != true || !isSplitCreativeMessage(text)) return emptyList()
    val input = restoreCreativeInput(text)
    return buildList {
        if (input.scene.isNotEmpty()) add(CreativeBubbleField("scene", "场景与动作", input.scene))
        if (input.dialogue.isNotEmpty()) add(CreativeBubbleField("speech", "我", input.dialogue))
    }
}

@Suppress("DEPRECATION")
@Composable
internal fun CreativeSplitBubble(
    fields: List<CreativeBubbleField>,
    original: String,
    modifier: Modifier,
    interactive: Boolean,
    commands: List<TurnCommand>,
) {
    val clipboard = LocalClipboardManager.current
    // Selecting one field copies its actual text. Full-message copy retains
    // the existing serialized source, including its original mode delimiters.
    val fieldCommands = commands + TurnCommand("复制整条原文") { clipboard.setText(AnnotatedString(original)) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (field in fields) {
            val tag = "creative.bubble." + field.key
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(field.title, Modifier.testTag("$tag.title"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (interactive) SelectableBody(field.text, Modifier.testTag("$tag.body"),
                    translate = false, turnCommands = fieldCommands)
                else Text(field.text, Modifier.testTag("$tag.body"), style = writeBodyStyle())
            }
        }
    }
}
