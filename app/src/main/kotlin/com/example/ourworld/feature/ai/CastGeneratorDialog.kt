package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.write.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
private fun ReferenceChoice(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).toggleable(checked, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null)
        Text(label, Modifier.padding(start = 10.dp))
    }
}

// 生成和预览共用一个浮层，临时角色在用户确认前不进入副本。
@Composable
internal fun CastGeneratorDialog(repository: CreativeRepository, onClose: () -> Unit, onImported: (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var count by remember { mutableIntStateOf(5) }
    var brief by remember { mutableStateOf("") }
    var world by remember { mutableStateOf(true) }
    var existing by remember { mutableStateOf(true) }
    var story by remember { mutableStateOf(false) }
    var drafts by remember { mutableStateOf(emptyList<CastDraft>()) }
    var skipped by remember { mutableStateOf(emptySet<Int>()) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var existingNames by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(repository) {
        try {
            existingNames = repository.characters().mapTo(mutableSetOf()) { it.name.trim().lowercase() }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = aiError(e) }
    }
    var job by remember { mutableStateOf<Job?>(null) }
    var saving by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    val busy = job != null || saving
    val selected = drafts.filterIndexed { i, _ -> i !in skipped }

    val oversize = selected.any { characterProfileLength(it.profile) > CREATIVE_CHARACTER_PROFILE_LIMIT }
    val duplicates = selected.groupingBy { it.name.trim().lowercase() }.eachCount()
        .filter { it.value > 1 || it.key in existingNames }.keys

    fun close() {
        if (!busy) {
            if (drafts.isEmpty()) onClose() else discard = true
        }
    }
    fun generate(rewrite: Int? = null, restart: Boolean = false) {
        if (busy) return
        focus.clearFocus()
        error = null
        val request = CastRequest(count, brief, world, existing, story, if (restart) emptyList() else drafts, rewrite)
        job = scope.launch {
            try {
                repository.generateCast(request) {
                    if (restart) skipped = emptySet()
                    drafts = it
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = aiError(e) }
            finally { job = null }
        }
    }

    val index = editing
    if (index != null) {
        val role = drafts[index]
        var pending by remember(index) { mutableStateOf(CreativeCharacter("", role.name, role.profile)) }
        CreativeCharacterEditor(pending, { pending = it }, false, error,
            onCancel = { editing = null; error = null }, onDelete = {},
            onSave = { name, profile ->
                try {
                    val updated = checkedCast(listOf(CastDraft(name, profile)), emptyList()).single()
                    drafts = drafts.toMutableList().also { it[index] = updated }
                    editing = null
                    error = null
                } catch (e: Exception) { error = aiError(e) }
            }, preview = true)
        return
    }
    if (discard || reset) {
        AlertDialog(onDismissRequest = { reset = false; discard = false },
            title = { Text(if (discard) "放弃本次预览？" else "重新生成全部角色？") },
            text = { Text(if (discard) "尚未载入的角色将丢失。" else "生成成功后将替换当前预览，副本中的角色不受影响。") },
            dismissButton = { TextButton(onClick = { reset = false; discard = false }) { Text("取消") } },
            confirmButton = { TextButton(onClick = {
                if (discard) onClose() else { reset = false; generate(restart = true) }
            }) { Text(if (discard) "放弃" else "重新生成") } })
        return
    }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.imePadding().padding(16.dp).widthIn(max = 560.dp).fillMaxWidth().heightIn(max = 680.dp),
            shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("AI 批量生成", style = MaterialTheme.typography.titleLarge)
                        Text("载入副本 · " + repository.copyName, color = MaterialTheme.colorScheme.primary,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    }
                    IconButton(enabled = !busy, onClick = ::close) {
                        Icon(painterResource(R.drawable.ic_home_close), "关闭批量生成")
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (job != null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("正在生成 · 已有 ${drafts.size} / $count 人", style = MaterialTheme.typography.bodySmall)
                }
                LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                    if (drafts.isEmpty()) {
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("人数（1–20）", Modifier.weight(1f))
                                OutlinedButton(enabled = !busy && count > 1, onClick = { count-- },
                                    modifier = Modifier.testTag("cast.minus"), contentPadding = PaddingValues(0.dp)) { Text("−") }
                                Text(count.toString(), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
                                OutlinedButton(enabled = !busy && count < 20, onClick = { count++ },
                                    modifier = Modifier.testTag("cast.plus"), contentPadding = PaddingValues(0.dp)) { Text("＋") }
                            }
                        }
                        item {
                            OutlinedTextField(brief, { brief = it }, enabled = !busy,
                                label = { Text("生成要求（选填）") }, placeholder = { Text("例如，一支海上搜救队，有不同的专长和彼此隐瞒的秘密。") },
                                minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth().testTag("cast.brief"))
                        }
                        item {
                            Text("参考内容", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            ReferenceChoice("世界设定", world) { if (!busy) world = it }
                            ReferenceChoice("已有角色", existing) { if (!busy) existing = it }
                            ReferenceChoice("剧情概要", story) { if (!busy) story = it }
                            Text(if (repository.online) "在线生成可能产生 API 费用，确认后才载入。"
                                else "由本机创作模型分批生成，确认后才载入。", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("已选 ${selected.size} / ${drafts.size}", Modifier.weight(1f))
                                TextButton(enabled = !busy, onClick = {
                                    skipped = if (skipped.isEmpty()) drafts.indices.toSet() else emptySet()
                                }) { Text(if (skipped.isEmpty()) "全不选" else "全选") }
                            }
                        }
                        itemsIndexed(drafts) { i, role ->
                            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(i !in skipped, enabled = !busy, onCheckedChange = {
                                            skipped = if (it) skipped - i else skipped + i
                                        }, modifier = Modifier.testTag("cast.check.$i"))
                                        Text(role.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                        if (i !in skipped && role.name.trim().lowercase() in duplicates)
                                            Text("重名", color = MaterialTheme.colorScheme.error)
                                        if (characterProfileLength(role.profile) > CREATIVE_CHARACTER_PROFILE_LIMIT)
                                            Text("超过 600 字", color = MaterialTheme.colorScheme.error)
                                    }
                                    // 默认收起长人设，便于一次比较多名角色。
                                    var expanded by remember(role.profile) { mutableStateOf(false) }
                                    Text(role.profile, style = MaterialTheme.typography.bodyMedium,
                                        maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "展开") }
                                        Spacer(Modifier.weight(1f))
                                        TextButton(enabled = !busy, onClick = { error = null; editing = i }) { Text("编辑") }
                                        TextButton(enabled = !busy, onClick = { generate(i) }) { Text("重写人设") }
                                    }
                                }
                            }
                        }
                    }
                }
                if (duplicates.isNotEmpty()) Text("有同名角色，请改名或取消勾选", color = MaterialTheme.colorScheme.error)
                else if (oversize) Text("选中的角色设定超过 600 字，请编辑或取消勾选", color = MaterialTheme.colorScheme.error)
                else error?.let { Text(it, color = MaterialTheme.colorScheme.error, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                if (job != null) {
                    TextButton(onClick = { job?.cancel() }) { Text("停止生成") }
                } else if (drafts.isEmpty()) {
                    Button(onClick = { generate() }, modifier = Modifier.fillMaxWidth().testTag("cast.generate")) { Text("开始生成") }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = !saving, onClick = {
                            if (drafts.size < count) generate() else reset = true
                        }) { Text(if (drafts.size < count) "继续生成" else "全部重生成") }
                        Spacer(Modifier.weight(1f))
                        Button(enabled = !saving && selected.isNotEmpty() && duplicates.isEmpty() && !oversize, modifier = Modifier.testTag("cast.import"),
                            onClick = {
                                saving = true
                                error = null
                                scope.launch {
                                    try {
                                        repository.importCast(selected)
                                        onImported(selected.size)
                                    } catch (e: CancellationException) { throw e }
                                    catch (e: Exception) { error = aiError(e) }
                                    finally { saving = false }
                                }
                            }) { Text("载入 ${selected.size} 人") }
                    }
                }
            }
        }
    }
}
