package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.example.ourworld.core.data.ApiError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CreativeMemoryRulesDialog(
    repository: CreativeRepository,
    characters: List<CreativeCharacter>,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var rules by remember(repository) { mutableStateOf<List<CreativeMemoryRule>?>(null) }
    var editing by remember(repository) { mutableStateOf<CreativeMemoryRule?>(null) }
    var confirmingDelete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }
    val roleNames = characters.associate { it.id to it.name }

    LaunchedEffect(repository, refresh) {
        try {
            rules = repository.memoryRules()
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            error = "暂时无法读取记忆规则"
        }
    }

    val draft = editing
    if (draft != null) {
        if (confirmingDelete) {
            AlertDialog(
                onDismissRequest = { if (!busy) confirmingDelete = false },
                title = { Text("删除规则？") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(draft.triggerLabel)
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                },
                dismissButton = { TextButton(enabled = !busy, onClick = { confirmingDelete = false; error = null }) { Text("取消") } },
                confirmButton = {
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                repository.deleteMemoryRule(draft.id)
                                rules = rules.orEmpty().filterNot { it.id == draft.id }
                                confirmingDelete = false
                                editing = null
                            } catch (failure: Exception) {
                                if (failure is CancellationException) throw failure
                                error = "暂时无法删除规则"
                            } finally {
                                busy = false
                            }
                        }
                    }) { Text("确认删除") }
                },
            )
        } else {
            MemoryRuleEditor(
                draft, characters, busy, error,
                onChange = { editing = it },
                onClose = { editing = null; error = null },
                onDelete = { confirmingDelete = true; error = null },
                onSave = {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val saved = repository.saveMemoryRule(draft)
                            val previous = rules.orEmpty()
                            rules = if (draft.id.isBlank()) previous + saved
                            else previous.map { if (it.id == saved.id) saved else it }
                            editing = null
                        } catch (failure: Exception) {
                            if (failure is CancellationException) throw failure
                            error = (failure as? ApiError)?.message ?: "暂时无法保存规则"
                        } finally {
                            busy = false
                        }
                    }
                },
            )
        }
        return
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("记忆规则") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text("衣物规则可在「场景与动作」里匹配动作词和衣物词。", style = MaterialTheme.typography.bodySmall)
                    if (characters.isEmpty()) Text("先在「设定 → 角色」中新增角色。")
                    else if (rules?.isEmpty() == true) Text("暂无自定义规则。")
                    if (rules == null && error == null) Text("正在读取规则…")
                }
                error?.let { message ->
                    item {
                        Text(message, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { error = null; refresh++ }) { Text("重试") }
                    }
                }
                items(rules.orEmpty(), key = { it.id }) { rule ->
                    TextButton(onClick = { editing = rule; error = null }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(rule.triggerLabel, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val role = roleNames[rule.characterId].orEmpty()
                            val status = if (rule.enabled) "" else " · 已停用"
                            Text(
                                "$role · ${rule.operation.label}$status",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    HorizontalDivider()
                }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("关闭") } },
        confirmButton = {
            TextButton(enabled = rules != null && characters.isNotEmpty(), onClick = {
                editing = CreativeMemoryRule(
                    id = "", characterId = characters.first().id,
                    operation = CreativeMemoryOperation.Auto, match = CreativeRuleMatch.Keywords,
                )
                error = null
            }) { Text("新增规则") }
        },
    )
}

@Composable
private fun MemoryRuleEditor(
    draft: CreativeMemoryRule,
    characters: List<CreativeCharacter>,
    busy: Boolean,
    error: String?,
    onChange: (CreativeMemoryRule) -> Unit,
    onClose: () -> Unit,
    onDelete: () -> Unit,
    onSave: () -> Unit,
) {
    val clothing = draft.operation.section == null
    val keyword = clothing && draft.match == CreativeRuleMatch.Keywords
    val options = CreativeMemoryOperation.entries.filter { keyword || it != CreativeMemoryOperation.Auto }
    // 关键词规则从场景里取出具体衣物，整句规则使用填写的固定内容。
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        modifier = Modifier.systemBarsPadding().imePadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        title = { Text(if (draft.id.isBlank()) "新增记忆规则" else "编辑记忆规则") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    RuleChoice("角色", characters.firstOrNull { it.id == draft.characterId }?.name.orEmpty(), characters, busy, { it.name }) {
                        onChange(draft.copy(characterId = it.id))
                    }
                    RuleChoice("操作", draft.operation.label, options, busy, { it.label }) {
                        onChange(draft.copy(operation = it, match = if (it.section == null) draft.match else CreativeRuleMatch.Exact))
                    }
                    if (clothing) RuleChoice("匹配", draft.match.label, CreativeRuleMatch.entries, busy, { it.label }) { match ->
                        val operation = if (match == CreativeRuleMatch.Exact && draft.operation == CreativeMemoryOperation.Auto) {
                            CreativeMemoryOperation.Wear
                        } else draft.operation
                        onChange(draft.copy(match = match, operation = operation))
                    }
                }
                item {
                    OutlinedTextField(
                        draft.trigger, { onChange(draft.copy(trigger = it)) },
                        label = { Text(if (keyword) "动作词" else "触发场景") },
                        placeholder = if (keyword) ({ Text("穿、脱、换") }) else null,
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 2, enabled = !busy,
                    )
                }
                if (!clothing) item {
                    OutlinedTextField(
                        draft.topic, { onChange(draft.copy(topic = it)) },
                        label = { Text(if (draft.operation == CreativeMemoryOperation.State) "状态名称" else "条目名称（选填）") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true, enabled = !busy,
                    )
                }
                if (keyword) item {
                    OutlinedTextField(
                        draft.clothingWords, { onChange(draft.copy(clothingWords = it)) },
                        label = { Text("衣物词") },
                        placeholder = { Text("毛衣、短袖") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3, enabled = !busy,
                    )
                }
                else item {
                    OutlinedTextField(
                        draft.value, { onChange(draft.copy(value = it)) },
                        label = { Text(if (clothing) "衣物名称" else "写入内容") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3, enabled = !busy,
                    )
                }
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("启用规则", modifier = Modifier.weight(1f))
                        Switch(
                            checked = draft.enabled, onCheckedChange = { onChange(draft.copy(enabled = it)) }, enabled = !busy,
                            modifier = Modifier.semantics { contentDescription = "启用规则" },
                        )
                    }
                    if (draft.id.isNotBlank()) TextButton(enabled = !busy, onClick = onDelete) {
                        Text("删除规则", color = MaterialTheme.colorScheme.error)
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("取消") } },
        confirmButton = {
            val result = if (keyword) draft.clothingWords else draft.value
            TextButton(enabled = !busy && draft.trigger.isNotBlank() && result.isNotBlank(), onClick = onSave) { Text("保存") }
        },
    )
}

@Composable
private fun <T> RuleChoice(
    label: String,
    selection: String,
    options: List<T>,
    busy: Boolean,
    display: (T) -> String,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, enabled = !busy && options.isNotEmpty()) {
            Text("$label · $selection")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(display(option)) }, onClick = {
                    expanded = false
                    onSelect(option)
                })
            }
        }
    }
}
