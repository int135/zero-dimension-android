package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.write.translation.SelectableBody
import com.example.write.translation.TurnCommand
import com.example.write.writeBodyStyle

@Composable
internal fun ChatMessage(
    message: AiMessage,
    interactive: Boolean = false,
    onRollback: (() -> Unit)? = null,
    rollbackEnabled: Boolean = false,
    rollbackLabel: String = "回滚此轮",
    draftLabel: String = "片段送至章节草稿",
    onDraft: ((String) -> Unit)? = null,
    onNovel: (() -> Unit)? = null,
    onRecall: (() -> Unit)? = null,
    showCreativeSplit: Boolean = false,
) = key(message.id, message.role) {
    val fromUser = message.role == "user"
    val fields = if (showCreativeSplit) message.creativeBubbleFields() else emptyList()
    val commands = buildList {
        if (onRecall != null) add(TurnCommand("撤回这条消息", onRecall))
        if (onNovel != null) add(TurnCommand("到这里成章", onNovel))
        if (rollbackEnabled && onRollback != null) add(TurnCommand(rollbackLabel, onRollback))
    }
    val body: @Composable (Modifier) -> Unit = { modifier ->
        if (fields.isNotEmpty()) {
            CreativeSplitBubble(fields, message.text, modifier, interactive, commands)
        } else if (!interactive) {
            Text(message.text, modifier, style = writeBodyStyle())
        } else {
            SelectableBody(
                message.text, modifier,
                translate = !fromUser && message.complete && message.text.isNotBlank(),
                excerptLabel = draftLabel, onExcerpt = onDraft,
                turnCommands = commands,
            )
        }
    }
    Box(Modifier.fillMaxWidth(),
        contentAlignment = if (fromUser) AbsoluteAlignment.TopRight else AbsoluteAlignment.TopLeft) {
        if (fromUser) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(16.dp)) {
                body(Modifier.padding(12.dp))
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                body(Modifier)
                message.stateProblem?.let { reason ->
                    Text("状态未确认 · $reason", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
