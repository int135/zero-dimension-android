package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.ourworld.feature.ai.state.StateBaseline
import com.example.ourworld.feature.ai.state.StateOwner
import com.example.ourworld.feature.ai.state.StateScope
import com.example.ourworld.feature.ai.state.statePath
import com.example.ourworld.feature.ai.state.stateValue
import com.example.ourworld.feature.ai.state.toEditorText
import org.json.JSONObject

private fun StateBaseline.summary(owner: StateOwner): String {
    val data = JSONObject(owner.snapshot.json)
    val fields = schema.forScope(owner.scope)
    val details = fields.asSequence().filterNot { it.id == "overview" }.mapNotNull { field ->
        val value = when (val item = data.stateValue(field.path)) {
            null -> return@mapNotNull null
            is Boolean -> if (item) "是" else "否"
            else -> item.toEditorText().trim().replace("\n", "、")
        }
        val label = statePath(field.path)?.lastOrNull() ?: field.path
        if (value.isBlank()) null else "$label：$value"
    }.distinct().joinToString(" · ")
    if (details.isNotEmpty()) return details
    val overview = fields.firstOrNull { it.id == "overview" } ?: return ""
    return data.stateValue(overview.path)?.toEditorText()?.trim()?.takeIf(String::isNotBlank)
        ?.let { "旧版手动概述：$it" }.orEmpty()
}

internal fun StateBaseline.chatPreview(): String {
    val latest = owners.sortedByDescending { it.snapshot.version }
        .firstNotNullOfOrNull { owner ->
            val value = summary(owner)
            if (value.isBlank()) null else owner.title + " · " + value
        }
    return latest ?: if (owners.isEmpty()) "先添加角色" else "等待剧情更新"
}

private val StateOwner.title get() = if (scope == StateScope.Scene) "场景状态" else name

@Composable
internal fun CreativeStatePanel(
    state: StateBaseline,
    onEdit: (StateOwner) -> Unit,
    onEditFields: () -> Unit,
    onClose: () -> Unit,
    readOnly: Boolean = false,
    offstage: Set<String> = emptySet(),
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("角色记忆档案") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(
                        if (readOnly) "正文生成中。本轮状态已写入，若正文中断将恢复上一轮。"
                        else if (state.owners.none { it.scope == StateScope.Role }) {
                            "在「设定 → 角色」里新增角色，AI 才能跟踪该角色。"
                        } else "点击角色可校正状态。这里显示当前章节的记录，不包含后续剧情。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(state.owners, key = { it.scope.name + it.id }) { owner ->
                    val summary = remember(state, owner) { state.summary(owner) }
                    TextButton(onClick = { onEdit(owner) }, enabled = !readOnly, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(owner.title + if (owner.target in offstage) " · 本轮不在场，保留原记录" else "",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary)
                            Text(
                                summary.ifBlank { if (readOnly) "暂无记录" else "暂无状态，可手动填写" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                if (!readOnly) item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(onClick = onEditFields) { Text("状态字段") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("返回") } },
    )
}
