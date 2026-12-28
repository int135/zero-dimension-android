package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import com.example.write.localai.AiSettings
import com.example.write.novel.NovelCutoff
import com.example.write.novel.NovelSource
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.core.data.LocalModelClient
import com.example.write.workspace.WorkspaceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

@Composable
internal fun CreativeScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    chapterId: Long? = null,
    onNovel: (NovelCutoff) -> Unit = {},
) {
    key(chapterId) { CreativeDesk(onBack, modifier, chapterId, onNovel) }
}

@Composable
private fun CreativeDesk(onBack: () -> Unit, modifier: Modifier, chapterId: Long?, onNovel: (NovelCutoff) -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { CreativeStore.get(context) }
    val aiRevision by AiSettings.changes.collectAsState()
    val model = remember(context, aiRevision) { LocalModelClient(context) }
    val workspace = remember(context) { WorkspaceStore(context) }
    var chapter by remember { mutableStateOf<CreativeChapter?>(null) }
    var linking by remember { mutableStateOf<CreativeCopy?>(null) }
    val scope = rememberCoroutineScope()
    var copies by remember { mutableStateOf(emptyList<CreativeCopy>()) }
    var selected by remember { mutableStateOf<String?>(null) }
    var managing by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CreativeCopy?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<CreativeCopy?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun reload(chosen: String? = null) {
        val target = if (chapterId == null) {
            if (chosen != null) store.select(chosen)
            store.selected()
        } else {
            val (source, id) = openCreativeChapter(workspace, chapterId, store, chosen)
            if (chosen != null) store.select(id) // Only an explicit link changes the workspace selection.
            chapter = source
            id
        }
        copies = store.copies()
        selected = target
    }

    fun action(block: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                error = (failure as? ApiError)?.message ?: "暂时无法读写本机创作副本"
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(store) { action { reload() } }

    AiLayout(modifier) {
        val active = copies.firstOrNull { it.id == selected }
        if (active == null) {
            val nav = com.example.write.LocalCreativeNav.current
            if (nav != null) com.example.write.CreativeTabs(nav) else TextButton(onClick = onBack) { Text("返回") }
            Text(error ?: "正在读取创作副本…")
            if (error != null) TextButton(onClick = { action { reload() } }) { Text("重试") }
        } else {
            // 每个副本用独立的聊天编辑状态。切回时从本机恢复会话与草稿。
            key(active.id) {
                val repository = remember(store, model, active.id, active.recall, chapter) {
                    CreativeRepository(store, model, active, chapter)
                }
                val editor = remember(active.id, active.recall, chapter) { ChatEditor() }
                Chat(
                    repository, editor, onBack,
                    manuscript = chapter,
                    offerDraft = { text ->
                        val id = checkNotNull(chapterId)
                        withContext(Dispatchers.IO) {
                            workspace.offerDraft(id, text, active.id)
                        }
                    },
                    saveChapterContinuation = { story ->
                        val source = checkNotNull(story.source)
                        val target = checkNotNull(chapterId)
                        if (source.chapter != target) throw StoryIssue("续写不属于当前章节。")
                        withContext(Dispatchers.IO) {
                            workspace.offerContinuation(target, story.body, active.id, source.revision)
                        }
                    },
                    modifier = Modifier.weight(1f),
                    copyName = active.name,
                    onOpenCopies = { managing = true },
                    onNovel = { id -> onNovel(NovelCutoff(active.id, NovelSource.CREATIVE, id.toString())) },
                )
            }
        }
    }

    linking?.let { copy ->
        AlertDialog(
            onDismissRequest = { if (!busy) linking = null },
            title = { Text("连接「" + copy.name + "」？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("本章之后会沿用该副本的角色、对话与记忆。如果另一本书也连接这个副本，两者会共享创作记录。原副本内容仍保留。")
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { linking = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    action {
                        reload(copy.id)
                        linking = null
                        managing = false
                    }
                }) { Text("连接副本") }
            },
        )
    }

    if (managing && editing == null && !creating && deleting == null && linking == null) {
        AlertDialog(
            onDismissRequest = { if (!busy) managing = false },
            title = { Text("创作副本") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (chapterId == null) "每个副本拥有自己的提示词和对话记忆。"
                        else "默认每章独立。选择已有副本可延续前章的角色、设定和记忆。")
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    LazyColumn(Modifier.heightIn(max = 350.dp)) {
                        items(copies, key = { it.id }) { copy ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    modifier = Modifier.weight(1f),
                                    enabled = !busy,
                                    onClick = {
                                        when {
                                            selected == copy.id && chapterId != null -> managing = false
                                            chapterId != null -> linking = copy
                                            else -> action {
                                                reload(copy.id)
                                                managing = false
                                            }
                                        }
                                    },
                                ) {
                                    Text(
                                        (if (copy.id == selected) "✓ " else "") + copy.name,
                                        modifier = Modifier.fillMaxWidth(),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                TextButton(enabled = !busy, onClick = { editing = copy }) { Text("编辑") }
                                TextButton(enabled = !busy, onClick = { deleting = copy }) { Text("删除") }
                            }
                        }
                    }
                }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { managing = false }) { Text("关闭") } },
            confirmButton = { TextButton(enabled = !busy, onClick = { creating = true }) { Text("新建副本") } },
        )
    }

    if (creating || editing != null) {
        CopyEditor(
            copy = editing,
            busy = busy,
            error = error,
            onClose = { creating = false; editing = null; error = null },
            onSave = { name, recall ->
                action {
                    val existing = editing
                    if (existing == null) {
                        if (chapterId == null) {
                            store.createAndSelect(name, recall)
                            reload()
                        } else {
                            reload(store.createChapterCopy(name, recall))
                        }
                        managing = false
                    } else {
                        store.updateCopy(existing.id, name, recall)
                        reload()
                    }
                    creating = false
                    editing = null
                }
            },
        )
    }

    deleting?.let { copy ->
        AlertDialog(
            onDismissRequest = { if (!busy) deleting = null },
            title = { Text("删除「" + copy.name + "」？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("将删除此副本的提示词、对话、输入草稿和记忆，所有关联章节都会失去该副本。场景中的所有地点、对话、角色经历和笔记也会一起删除。书稿正文和已送至章节的草稿不受影响。此操作无法撤销。")
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { deleting = null; error = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    action {
                        store.removeCopy(copy.id)
                        reload()
                        deleting = null
                    }
                }) { Text("确认删除") }
            },
        )
    }
}

@Composable
private fun CopyEditor(
    copy: CreativeCopy?,
    busy: Boolean,
    error: String?,
    onClose: () -> Unit,
    onSave: (name: String, recall: Boolean) -> Unit,
) {
    var name by remember(copy) { mutableStateOf(copy?.name.orEmpty()) }
    var recall by remember(copy) { mutableStateOf(copy?.recall ?: false) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(if (copy == null) "新建副本" else "编辑副本") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= 30) name = it },
                    label = { Text("副本名称") },
                    enabled = !busy,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("记住副本内其他会话", Modifier.weight(1f))
                    androidx.compose.material3.Switch(checked = recall, enabled = !busy, onCheckedChange = { recall = it })
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("取消") } },
        confirmButton = {
            TextButton(enabled = !busy && name.isNotBlank(), onClick = { onSave(name.trim(), recall) }) { Text("保存") }
        },
    )
}

