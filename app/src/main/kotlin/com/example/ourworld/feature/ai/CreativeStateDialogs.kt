package com.example.ourworld.feature.ai

import com.example.write.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.ourworld.feature.ai.state.OVERVIEW_PATH
import com.example.ourworld.feature.ai.state.StateBaseline
import com.example.ourworld.feature.ai.state.StateField
import com.example.ourworld.feature.ai.state.StateKind
import com.example.ourworld.feature.ai.state.StateOwner
import com.example.ourworld.feature.ai.state.StateSchema
import com.example.ourworld.feature.ai.state.StateScope
import com.example.ourworld.feature.ai.state.stateValue
import com.example.ourworld.feature.ai.state.toEditorText
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun CreativeStateSchemaDialog(
    schema: StateSchema, working: Boolean, error: String?, onClose: () -> Unit, onSave: (StateSchema) -> Unit,
    rolesOnly: Boolean = false,
) {
    var draft by remember(schema) { mutableStateOf(schema.fields) }
    fun update(field: StateField) {
        draft = draft.map { if (it.id == field.id) field else it }
    }
    AlertDialog(
        onDismissRequest = { if (!working) onClose() },
        modifier = Modifier.imePadding(),
        title = { Text("状态字段") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(if (rolesOnly) "仅调整当前会话的角色字段。每条路径对应一个字段，例如 /随身物品。"
                        else "每条路径声明一个字段，例如 /外观/衣物。你可以指定角色或共享场景，锁定字段由用户手动填写。")
                    if (schema.fields.any { previous -> draft.none { it.id == previous.id } }) {
                        Text(if (rolesOnly) "保存后会移除本会话各轮中已删除字段的值。" else "保存后会移除已删除字段的当前值。", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(enabled = !working && draft.size < 24, onClick = {
                        draft = listOf(StateField(UUID.randomUUID().toString(), "")) + draft
                    }) { Text("新增字段") }
                }
                items(draft, key = { it.id }) { field ->
                    OutlinedTextField(value = field.path, onValueChange = { update(field.copy(path = it)) },
                        label = { Text("状态路径") }, singleLine = true, enabled = !working, modifier = Modifier.fillMaxWidth())
                    Row {
                        if (!rolesOnly) TextButton(enabled = !working, onClick = {
                            update(field.copy(scope = if (field.scope == StateScope.Role) StateScope.Scene else StateScope.Role))
                        }) { Text(if (field.scope == StateScope.Role) "角色" else "场景") }
                        TextButton(enabled = !working, onClick = {
                            update(field.copy(kind = StateKind.entries[(field.kind.ordinal + 1) % StateKind.entries.size]))
                        }) { Text(field.kind.title) }
                        if (!rolesOnly) TextButton(enabled = !working, onClick = { update(field.copy(locked = !field.locked)) }) {
                            Text(if (field.locked) "仅手动" else "可自动")
                        }
                        AiToolButton(R.drawable.ic_ai_delete, "移除字段", !working, { draft = draft.filterNot { it.id == field.id } })
                    }
                }
                error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            }
        },
        dismissButton = { TextButton(enabled = !working, onClick = onClose) { Text("取消") } },
        confirmButton = {
            TextButton(enabled = !working && draft.all { it.path.isNotBlank() }, onClick = {
                onSave(StateSchema(draft.map { field ->
                    val path = field.path.trim()
                    field.copy(path = if (path.startsWith('/')) path else "/$path")
                }))
            }) { Text("保存") }
        },
    )
}

@Composable
internal fun CreativeStateValuesDialog(
    baseline: StateBaseline, owner: StateOwner, working: Boolean, error: String?,
    onClose: () -> Unit, onSave: (Map<String, String>) -> Unit,
    interaction: CreativeCharacterInteraction? = null,
    onGenerate: (suspend () -> String)? = null,
    generationNote: String? = null,
) {
    // 输入框只展示框架允许的字段，草稿仅提交用户确实编辑过的值。
    val initial = remember(owner) { JSONObject(owner.snapshot.json) }
    var edits by remember(owner) { mutableStateOf(emptyMap<String, String>()) }
    var showInteraction by remember(owner) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var generating by remember(owner) { mutableStateOf(false) }
    var suggestion by remember(owner) { mutableStateOf<String?>(null) }
    var generationError by remember(owner) { mutableStateOf<String?>(null) }
    val busy = working || generating
    val fields = baseline.schema.forScope(owner.scope)
        // 有细分字段时，不再额外展示空的旧概述；已有概述仍可查看、校正。
        .filterNot { it.id == "overview" && initial.stateValue(it.path) == null && it.path !in edits }
        .sortedBy { it.id == "overview" }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        modifier = Modifier.imePadding(),
        title = { Text(if (owner.scope == StateScope.Scene) "场景状态" else owner.name) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text("清空字段可移除记录。标为「仅手动」的内容不会被 AI 改写。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (onGenerate != null) item {
                    TextButton(enabled = !busy, onClick = {
                        generating = true
                        generationError = null
                        scope.launch {
                            try {
                                suggestion = onGenerate()
                            } catch (failure: Exception) {
                                if (failure is CancellationException) throw failure
                                generationError = (failure as? StoryIssue)?.message ?: aiError(failure)
                            } finally { generating = false }
                        }
                    }) { Text(if (generating) "正在整理…" else "生成此角色记忆草稿") }
                    generationNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    generationError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    suggestion?.let { proposed ->
                        OutlinedTextField(proposed, { suggestion = it }, label = { Text("记忆草稿（尚未保存）") },
                            enabled = !busy, modifier = Modifier.fillMaxWidth(), maxLines = 5)
                        TextButton(enabled = !busy && proposed.isNotBlank() && proposed.length <= 1200,
                            onClick = {
                                edits = edits + (OVERVIEW_PATH to proposed.trim())
                                suggestion = null
                            }) { Text("用这份草稿") }
                    }
                }
                interaction?.let { turn ->
                    item {
                        TextButton(onClick = { showInteraction = !showInteraction }) {
                            Text(if (showInteraction) "收起最近互动" else "查看最近互动")
                        }
                    }
                    if (showInteraction) item {
                        Text(turn.thread.title, style = MaterialTheme.typography.titleSmall)
                        Text(turn.input, style = MaterialTheme.typography.bodySmall)
                        Text(turn.reply, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                items(fields, key = { it.id }) { field ->
                    OutlinedTextField(
                        value = edits[field.path] ?: when (val value = initial.stateValue(field.path)) {
                            is Boolean -> if (value) "是" else "否"
                            else -> value?.toEditorText().orEmpty()
                        },
                        onValueChange = { edits = edits + (field.path to it) },
                        label = { Text(if (field.id == "overview") "旧版概述 · 仅手动"
                            else field.path.removePrefix("/") + if (field.locked) " · 仅手动" else "") },
                        supportingText = when (field.kind) {
                            StateKind.List -> ({ Text("每行一项") })
                            StateKind.Flag -> ({ Text("填是或否") })
                            else -> null
                        },
                        enabled = !busy,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("取消") } },
        confirmButton = { TextButton(enabled = !busy, onClick = { onSave(edits) }) { Text("保存") } },
    )
}
