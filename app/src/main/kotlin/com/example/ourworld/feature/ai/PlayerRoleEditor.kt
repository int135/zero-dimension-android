package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

// null closes the editor; an empty card is still a valid, editable draft.
internal val playerRoleDraftSaver = Saver<PlayerRoleCard?, String>(
    save = { draft ->
        // Do not put an oversized unsaved paste into the Activity's saved-state Bundle.
        draft?.takeIf { card ->
            listOf(card.name, card.identity, card.personality, card.background, card.relationships, card.customPrompt)
                .all { field -> field.length <= 3600 }
        }?.encode()
    },
    restore = { PlayerRoleCard.decode(it) },
)

@Composable
internal fun PlayerRoleEditor(
    card: PlayerRoleCard,
    onChange: (PlayerRoleCard) -> Unit,
    working: Boolean,
    error: String?,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!working) onCancel() },
        modifier = Modifier.systemBarsPadding().imePadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        title = { Text("我的设定") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("这是你在当前副本扮演的主角，不是 AI 扮演的角色。各项均可留空。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                LazyColumn(Modifier.heightIn(max = 335.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        OutlinedTextField(value = card.name, onValueChange = { onChange(card.copy(name = it)) },
                            enabled = !working, label = { Text("姓名（可选）") },
                            modifier = Modifier.fillMaxWidth().testTag("creative.player-role.name"), singleLine = true,
                            supportingText = { Text("未填写时，不为你擅自起名。") })
                    }
                    item { PlayerField("身份", card.identity, working) { onChange(card.copy(identity = it)) } }
                    item { PlayerField("性格", card.personality, working) { onChange(card.copy(personality = it)) } }
                    item { PlayerField("背景", card.background, working) { onChange(card.copy(background = it)) } }
                    item { PlayerField("人物关系", card.relationships, working) { onChange(card.copy(relationships = it)) } }
                    item { PlayerField("自定义提示词", card.customPrompt, working) { onChange(card.copy(customPrompt = it)) } }
                }
            }
        },
        dismissButton = { TextButton(enabled = !working, onClick = onCancel) { Text("取消") } },
        confirmButton = { TextButton(enabled = !working, onClick = onSave,
            modifier = Modifier.testTag("creative.player-role.save")) { Text(if (working) "保存中" else "保存") } },
    )
}

@Composable
private fun PlayerField(label: String, value: String, working: Boolean, change: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = change, enabled = !working,
        label = { Text(label) }, modifier = Modifier.fillMaxWidth(), maxLines = 5)
}
