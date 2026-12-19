package com.example.write.workspace

import androidx.activity.compose.BackHandler
import com.example.write.LocalWriteDrawerIsOpen
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ChaptersScreen(
    store: WorkspaceStore,
    bookId: Long,
    onBack: () -> Unit,
    onOpenReader: (Long) -> Unit,
    onOpenCreative: (Long) -> Unit,
    initialChapterId: Long? = null
) {
    var chapter by rememberSaveable(bookId, initialChapterId) { mutableStateOf(initialChapterId) }
    var search by rememberSaveable(bookId) { mutableStateOf("") }
    var filter by rememberSaveable(bookId) { mutableIntStateOf(0) }
    val id = chapter
    if (id == null) {
        BackHandler(enabled = !LocalWriteDrawerIsOpen.current, onBack = onBack)
        Directory(store, bookId, search, { search = it }, filter, { filter = it },
            onBack = onBack, onEdit = { chapter = it }, onRead = onOpenReader)
    } else {
        key(bookId, id) {
            ChapterEditor(store, bookId, id, { chapter = null },
                { onOpenReader(id) }, { onOpenCreative(id) })
        }
    }
}

private sealed interface Change {
    data class Name(val label: String, val current: String = "", val submit: (String) -> Unit) : Change
    data class Delete(val message: String, val submit: () -> Unit) : Change
    data class Move(val chapter: ChapterRow) : Change
}

@Composable
private fun Directory(
    store: WorkspaceStore, bookId: Long, query: String, search: (String) -> Unit,
    filter: Int, chooseFilter: (Int) -> Unit, onBack: () -> Unit,
    onEdit: (Long) -> Unit, onRead: (Long) -> Unit
) {
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var data by remember(bookId) { mutableStateOf<Contents?>(null) }
    var dialog by remember { mutableStateOf<Change?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var folded by remember { mutableStateOf(emptySet<Long>()) }

    LaunchedEffect(bookId, query, refresh) {
        try {
            if (query.isNotBlank()) delay(200)
            data = withContext(Dispatchers.IO) { store.contents(bookId, query) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.workspaceMessage()
        }
    }

    fun write(block: () -> Long?) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val created = withContext(Dispatchers.IO) { block() }
                if (created != null) {
                    search("")
                    chooseFilter(0)
                    onEdit(created)
                } else {
                    refresh++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.workspaceMessage()
            } finally {
                busy = false
            }
        }
    }

    fun newChapter(volume: Volume) {
        dialog = Change.Name("新建章节 · ${volume.title}") { title ->
            write { store.createChapter(volume.id, title) }
        }
    }

    val contents = data
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, enabled = !busy) { Text("书库") }
            Text(contents?.book?.title ?: "目录", Modifier.weight(1f), maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
            if (contents != null) {
                Text("${contents.book.chapterCount} 章 · ${contents.book.wordCount} 字",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        OutlinedTextField(value = query, onValueChange = { search(it.take(128)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("workspace.search"),
            placeholder = { Text("搜索卷名、章名、正文或提纲") },
            trailingIcon = if (query.isNotEmpty()) {
                { TextButton(onClick = { search("") }) { Text("清空") } }
            } else null)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("全部", "草稿", "已定稿").forEachIndexed { i, label ->
                FilterChip(selected = filter == i, onClick = { chooseFilter(i) }, label = { Text(label) })
            }
            Spacer(Modifier.weight(1f))
            if (contents != null && query.isBlank() && filter == 0) {
                TextButton(onClick = {
                    folded = if (folded.isEmpty()) contents.volumes.map { it.id }.toSet() else emptySet()
                }) { Text(if (folded.isEmpty()) "收起" else "展开") }
            }
        }
        error?.let { message ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(message, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { error = null; refresh++ }) { Text("刷新") }
            }
        }
        if (contents == null) {
            if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        val grouped = remember(contents, filter) {
            contents.rows.filter { filter == 0 || (filter == 2) == it.finished }.groupBy { it.volumeId }
        }
        val filtered = query.isNotBlank() || filter != 0
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (filtered && grouped.isEmpty()) {
                item { Text("没有符合条件的章节", Modifier.padding(vertical = 24.dp)) }
            }
            contents.volumes.forEachIndexed { vi, volume ->
                val rows = grouped[volume.id].orEmpty()
                if (filtered && rows.isEmpty()) return@forEachIndexed
                val collapsed = !filtered && volume.id in folded
                item("v${volume.id}") {
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text((if (collapsed) "▸   " else "▾   ") + volume.title,
                                Modifier.weight(1f).clickable(enabled = !filtered) {
                                    folded = if (collapsed) folded - volume.id else folded + volume.id
                                }.padding(12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.SemiBold)
                            Text("${rows.size} 章", style = MaterialTheme.typography.labelMedium)
                            WorkspaceMenu(!busy) { close ->
                                Option("在本卷新建章节", close) { newChapter(volume) }
                                Option("重命名卷", close) {
                                    dialog = Change.Name("重命名卷", volume.title) {
                                        write { store.renameVolume(volume.id, it); null }
                                    }
                                }
                                if (vi > 0) Option("上移一卷", close) {
                                    write { store.moveVolume(volume.id, vi - 1); null }
                                }
                                if (vi < contents.volumes.lastIndex) Option("下移一卷", close) {
                                    write { store.moveVolume(volume.id, vi + 1); null }
                                }
                                if (!filtered && rows.isEmpty() && contents.volumes.size > 1) {
                                    Option("删除空卷", close) {
                                        dialog = Change.Delete("删除空卷「${volume.title}」？") {
                                            write { store.deleteVolume(volume.id); null }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (!collapsed && rows.isEmpty()) {
                    item("empty${volume.id}") {
                        TextButton(onClick = { newChapter(volume) }, enabled = !busy) {
                            Text("＋  写下本卷第一章")
                        }
                    }
                }
                if (!collapsed) items(rows.size, key = { "c${rows[it].id}" }) { i ->
                    val chapter = rows[i]
                    Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { onEdit(chapter.id) }
                        .padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 9.dp)) {
                            Text(chapter.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium)
                            val state = if (chapter.finished) "已定稿" else "草稿"
                            val pending = if (chapter.pending == 0) "" else "   ·   ${chapter.pending} 份待采纳"
                            Text("$state   ·   ${chapter.wordCount} 字$pending",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (chapter.snippet.isNotBlank()) {
                                Text(chapter.snippet, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        WorkspaceMenu(!busy) { close ->
                            Option("阅读本章", close) { onRead(chapter.id) }
                            Option("重命名章节", close) {
                                dialog = Change.Name("重命名章节", chapter.title) {
                                    write { store.renameChapter(chapter.id, it); null }
                                }
                            }
                            if (!filtered && i > 0) Option("上移一章", close) {
                                write { store.moveChapter(chapter.id, volume.id, i - 1); null }
                            }
                            if (!filtered && i < rows.lastIndex) Option("下移一章", close) {
                                write { store.moveChapter(chapter.id, volume.id, i + 1); null }
                            }
                            if (contents.volumes.size > 1) Option("移动到其他卷", close) {
                                dialog = Change.Move(chapter)
                            }
                            Option("删除章节", close) {
                                dialog = Change.Delete("删除「${chapter.title}」及其所有历史版本与待采纳草稿？此操作不能撤销。") {
                                    write { store.deleteChapter(chapter.id); null }
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = { dialog = Change.Name("新建卷") { title ->
                    write { store.createVolume(bookId, title); null }
                } },
                modifier = Modifier.testTag("workspace.addVolume"), enabled = !busy
            ) { Text("新建卷") }
            Button(onClick = { newChapter(contents.volumes.last()) },
                modifier = Modifier.weight(1f).testTag("workspace.addChapter"),
                enabled = !busy && contents.volumes.isNotEmpty()) { Text("＋  新建章节") }
        }
    }
    when (val action = dialog) {
        null -> Unit
        is Change.Name -> {
            var title by remember(action) { mutableStateOf(action.current) }
            AlertDialog(onDismissRequest = { dialog = null }, title = { Text(action.label, maxLines = 2) },
                text = {
                    OutlinedTextField(title, { title = it.take(Manuscript.MAX_TITLE) },
                        Modifier.testTag("workspace.name"), singleLine = true, label = { Text("名称") })
                }, confirmButton = {
                    TextButton(onClick = { dialog = null; action.submit(title.trim()) },
                        Modifier.testTag("workspace.confirm"), enabled = title.isNotBlank()) { Text("确定") }
                }, dismissButton = { TextButton(onClick = { dialog = null }) { Text("取消") } })
        }
        is Change.Delete -> ConfirmDelete(action.message, { dialog = null }) { dialog = null; action.submit() }
        is Change.Move -> AlertDialog(onDismissRequest = { dialog = null }, title = { Text("移动至卷末") },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(contents?.volumes.orEmpty().filter { it.id != action.chapter.volumeId }, key = { it.id }) { v ->
                        Text(v.title, Modifier.fillMaxWidth().clickable {
                            dialog = null
                            write { store.moveChapter(action.chapter.id, v.id); null }
                        }.padding(vertical = 14.dp))
                    }
                }
            }, confirmButton = { TextButton(onClick = { dialog = null }) { Text("取消") } })
    }
}

@Composable
internal fun ConfirmDelete(message: String, cancel: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = cancel, title = { Text("确认删除") }, text = { Text(message) },
        confirmButton = { TextButton(onClick = confirm) { Text("删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = cancel) { Text("取消") } })
}

@Composable
internal fun WorkspaceMenu(enabled: Boolean, content: @Composable (() -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.width(52.dp),
            contentPadding = PaddingValues(2.dp)) { Text("•••") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            content { open = false }
        }
    }
}

@Composable
internal fun Option(label: String, close: () -> Unit, action: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, onClick = { close(); action() })
}

internal fun Exception.workspaceMessage(): String = when (this) {
    is android.database.sqlite.SQLiteFullException -> "设备空间不足，未保存。请释放空间后重试。"
    is android.database.sqlite.SQLiteException -> "本地稿件库读写失败，请检查空间后重试。"
    else -> message?.take(160) ?: "操作未完成，请重试。"
}
