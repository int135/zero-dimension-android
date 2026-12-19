package com.example.ourworld.feature.ai

import com.example.write.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun CreativeChapterRow(
    title: String,
    enabled: Boolean,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    // 点击标题打开会话，右侧图标管理对应的目录项。
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            modifier = Modifier.weight(1f),
            enabled = enabled,
            onClick = onOpen,
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
        ) {
            Text(
                title,
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        AiToolButton(R.drawable.ic_ai_edit, "改名「$title」", enabled, onRename)
        AiToolButton(R.drawable.ic_ai_delete, "删除「$title」", enabled, onDelete)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
}

@Composable
internal fun RenameCreativeChapterDialog(
    chapter: AiThread,
    busy: Boolean,
    error: String?,
    onClose: () -> Unit,
    onSave: (String) -> Unit,
) {
    var title by remember(chapter.id) { mutableStateOf(chapter.title) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("编辑对话名称") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { if (it.length <= CREATIVE_TITLE_LIMIT) title = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("对话名称") },
                    singleLine = true,
                    enabled = !busy,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("取消") } },
        confirmButton = {
            TextButton(enabled = !busy && title.isNotBlank(), onClick = { onSave(title) }) { Text("保存") }
        },
    )
}

