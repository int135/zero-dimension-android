package com.example.write.workspace

import com.example.write.writeBodyStyle

import androidx.activity.compose.BackHandler
import com.example.write.LocalWriteDrawerIsOpen
import com.example.write.SaveBeforeDrawerNavigation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class EditorData(
    val book: Book,
    val chapter: Chapter,
    val previous: Chapter?,
    val drafts: List<PendingDraft>
)

private enum class Panel { OUTLINE, HISTORY, DRAFTS, ASSISTANT }

@Composable
internal fun ChapterEditor(
    store: WorkspaceStore, bookId: Long, chapterId: Long,
    onContents: () -> Unit, onRead: () -> Unit, onCreative: () -> Unit
) {
    var data by remember { mutableStateOf<EditorData?>(null) }
    var issue by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) {
        issue = null
        try {
            data = withContext(Dispatchers.IO) {
                val book = checkNotNull(store.book(bookId)) { "这本书已不存在" }
                val chapter = checkNotNull(store.chapter(chapterId)?.takeIf { it.bookId == bookId }) {
                    "本书中未找到该章节"
                }
                EditorData(book, chapter, store.previousChapter(chapterId), store.drafts(chapterId))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            issue = e.workspaceMessage()
        }
    }
    val loaded = data
    if (loaded == null) {
        BackHandler(enabled = !LocalWriteDrawerIsOpen.current, onBack = onContents)
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            TextButton(onClick = onContents) { Text("返回目录") }
            if (issue == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
                Text(issue.orEmpty(), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { reload++ }) { Text("重试") }
            }
        }
    } else {
        EditorForm(store, loaded, onContents, onRead, onCreative)
    }
}

@Composable
private fun EditorForm(
    store: WorkspaceStore, data: EditorData,
    onContents: () -> Unit, onRead: () -> Unit, onCreative: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val id = data.chapter.id
    val session = remember(id) {
        EditingSession(data.chapter, { revision, value, checkpoint ->
            store.saveChapter(id, revision, value.body, value.outline, value.finished, checkpoint)
        })
    }
    var saved by remember { mutableStateOf(data.chapter) }
    var field by remember { mutableStateOf(TextFieldValue(data.chapter.body)) }
    var outline by remember { mutableStateOf(data.chapter.outline) }
    var finished by remember { mutableStateOf(data.chapter.finished) }
    var edits by remember { mutableIntStateOf(0) }
    var written by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    var conflict by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<Panel?>(null) }
    var history by remember { mutableStateOf(emptyList<ChapterVersion>()) }
    var drafts by remember { mutableStateOf(data.drafts) }
    var invalid by remember { mutableStateOf<String?>(null) }

    fun markChanged() {
        session.type(ManuscriptText(field.text, outline, finished))
        edits++
        invalid = null
    }

    fun fail(e: Exception) {
        issue = e.workspaceMessage()
        conflict = e is RevisionConflict
    }

    fun saveDone(chapter: Chapter, generation: Int) {
        if (chapter.revision < saved.revision) return
        saved = chapter
        written = generation
        issue = null
        conflict = false
    }

    // All navigation, including system Back, waits for a successful commit.
    fun submit(
        update: ((Chapter) -> Chapter)? = null,
        then: () -> Unit = {}
    ) {
        if (busy) return
        busy = true
        val generation = edits
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    if (update == null) session.flush() else session.transform(update)
                }
                saveDone(result, generation)
                if (update != null) {
                    if (field.text != result.body) field = TextFieldValue(result.body, TextRange(result.body.length))
                    outline = result.outline
                    finished = result.finished
                    invalid = null
                }
                then()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(edits) {
        if (edits != written) {
            val generation = edits
            delay(session.delayMillis())
            try {
                val value = withContext(Dispatchers.IO) { session.flush() }
                if (generation == edits) saveDone(value, generation)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            }
        }
    }
    val view = LocalView.current
    DisposableEffect(view, session) {
        val lifecycle = view.findViewTreeLifecycleOwner()?.lifecycle
        fun lastFlush() {
            try {
                saveDone(session.flush(), edits)
            } catch (e: Exception) {
                fail(e)
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) lastFlush()
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            lastFlush()
        }
    }

    SaveBeforeDrawerNavigation { next -> submit(then = next) }
    BackHandler(enabled = !LocalWriteDrawerIsOpen.current) {
        if (panel != null) panel = null else submit(then = onContents)
    }
    val count = remember(field.text) { Manuscript.words(field.text) }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { submit(then = onContents) }, enabled = !busy,
                modifier = Modifier.testTag("workspace.contents")) { Text("目录") }
            Text(saved.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { submit(then = onRead) }, enabled = !busy,
                modifier = Modifier.testTag("workspace.read")) { Text("阅读") }
            WorkspaceMenu(!busy) { close ->
                Option(if (finished) "改为草稿" else "标记为定稿", close) {
                    finished = !finished
                    markChanged()
                    submit()
                }
                Option("版本历史", close) {
                    submit {
                        scope.launch {
                            try {
                                history = withContext(Dispatchers.IO) { store.versions(id) }
                                panel = Panel.HISTORY
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                fail(e)
                            }
                        }
                    }
                }
                Option("立即保存", close) { submit() }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val label = when {
                issue != null -> "请检查"
                busy || edits != written -> "保存中"
                else -> "已保存"
            }
            Text("$count 字  ·  ${if (finished) "已定稿" else "草稿"}  ·  $label",
                Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (drafts.isNotEmpty()) {
                TextButton(onClick = { submit { panel = Panel.DRAFTS } }, enabled = !busy,
                    modifier = Modifier.testTag("workspace.drafts")) { Text("待采纳 ${drafts.size}") }
            }
        }
        invalid?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        issue?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(it, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                if (conflict) {
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            try {
                                val recovered = withContext(Dispatchers.IO) {
                                    store.recoverCopy(id, field.text, outline, finished)
                                }
                                // Keep the newer chapter and save the entire local buffer alongside it.
                                if (recovered > 0) onContents()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                fail(e)
                            } finally {
                                busy = false
                            }
                        }
                    }) { Text("另存为新章") }
                } else {
                    TextButton(onClick = { submit() }, enabled = !busy) { Text("重试") }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = field, readOnly = busy,
            onValueChange = { next ->
                if (next.text.length > Manuscript.MAX_BODY) {
                    invalid = "此次输入超过单章 25 万字符限制，未插入。请先拆分章节。"
                } else {
                    val changed = field.text != next.text
                    field = next
                    if (changed) {
                        finished = false
                        markChanged()
                    }
                }
            },
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("workspace.body"),
            textStyle = writeBodyStyle(MaterialTheme.typography.bodyLarge),
            placeholder = { Text("从这里开始写……") }
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { panel = Panel.OUTLINE }, enabled = !busy,
                modifier = Modifier.testTag("workspace.outline")) { Text("提纲") }
            OutlinedButton(onClick = { submit { panel = Panel.ASSISTANT } }, enabled = !busy,
                modifier = Modifier.testTag("workspace.assist"), contentPadding = PaddingValues(horizontal = 12.dp)) {
                Text("写作助手")
            }
            Button(onClick = { submit(then = onCreative) }, enabled = !busy,
                modifier = Modifier.testTag("workspace.creative"), contentPadding = PaddingValues(horizontal = 12.dp)) {
                Text("创作室")
            }
        }
    }
    when (panel) {
        null -> Unit
        Panel.OUTLINE -> AlertDialog(onDismissRequest = { panel = null },
            title = { Text("本章提纲") },
            text = {
                Column {
                    OutlinedTextField(outline, { text ->
                        if (text.length <= Manuscript.MAX_OUTLINE) {
                            outline = text
                            markChanged()
                        } else invalid = "提纲最多 2 万字符，本次输入未写入"
                    }, Modifier.fillMaxWidth().heightIn(min = 150.dp, max = 320.dp),
                        placeholder = { Text("剧情节点、人物动机、伏笔……") })
                    Text("${outline.length} / ${Manuscript.MAX_OUTLINE}  ·  自动保存")
                    (invalid ?: issue)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { panel = null; submit() }) { Text("完成") } })
        Panel.ASSISTANT -> AssistantDialog(
            book = data.book, chapter = saved, previous = data.previous, selection = field.selection,
            onClose = { panel = null },
            onApply = { text ->
                panel = null
                submit(update = { current ->
                    store.saveChapter(id, current.revision, text.body, text.outline, text.finished, true)
                })
            },
            onKeep = { value ->
                panel = null
                submit(update = { current ->
                    store.offerDraft(id, value)
                    current
                }) {
                    scope.launch {
                        try {
                            drafts = withContext(Dispatchers.IO) { store.drafts(id) }
                            panel = Panel.DRAFTS
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            fail(e)
                        }
                    }
                }
            }
        )
        Panel.DRAFTS -> StoredTexts(drafts, emptyList(), { panel = null },
            onDraft = { draft, adopt ->
                panel = null
                submit(update = { current ->
                    if (adopt) store.acceptDraft(id, draft.id, current.revision) else {
                        store.discardDraft(id, draft.id)
                        current
                    }
                }) { drafts = drafts.filterNot { it.id == draft.id } }
            })
        Panel.HISTORY -> StoredTexts(emptyList(), history, { panel = null },
            onVersion = { version ->
                panel = null
                submit(update = { current -> store.restoreVersion(id, version.id, current.revision) })
            })
    }
}

@Composable
private fun StoredTexts(
    drafts: List<PendingDraft>,
    versions: List<ChapterVersion>,
    close: () -> Unit,
    onDraft: ((PendingDraft, Boolean) -> Unit)? = null,
    onVersion: ((ChapterVersion) -> Unit)? = null
) {
    val time = remember { SimpleDateFormat("MM-dd  HH:mm:ss", Locale.getDefault()) }
    var selected by remember { mutableStateOf<Long?>(null) }
    var delete by remember { mutableStateOf(false) }
    val draft = drafts.firstOrNull { it.id == selected }
    val version = versions.firstOrNull { it.id == selected }
    val isDraft = onDraft != null
    val back = { if (selected == null) close() else selected = null }
    AlertDialog(onDismissRequest = back, title = {
        Text(if (isDraft) "待采纳草稿" else "版本历史")
    }, text = {
        if (selected == null) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                item {
                    Text(if (isDraft) "确认后追加至章末，不会替换正文。" else
                        "保留最近 20 个回退点。每次重新编辑及重要修改前留档，恢复后可再撤回。",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (isDraft) items(drafts, key = { it.id }) { value ->
                    TextButton(onClick = { selected = value.id }, modifier = Modifier.fillMaxWidth()) {
                        Text(time.format(Date(value.createdAt)) + "\n" + value.body.take(60),
                            Modifier.fillMaxWidth(), maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    if (versions.isEmpty()) item { Text("暂无历史版本", Modifier.padding(top = 16.dp)) }
                    items(versions, key = { it.id }) { value ->
                        TextButton(onClick = { selected = value.id }, modifier = Modifier.fillMaxWidth()) {
                            Text(time.format(Date(value.savedAt)) + "  ·  ${Manuscript.words(value.body)} 字\n" +
                                value.body.take(60).ifBlank { "（正文为空）" }, Modifier.fillMaxWidth(),
                                maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().heightIn(max = 430.dp).verticalScroll(rememberScrollState())) {
                if (version != null) {
                    Text("恢复将替换本章正文、提纲和定稿状态。当前内容会先存入历史。")
                    Text("提纲：" + version.outline.ifBlank { "无" }, Modifier.padding(vertical = 12.dp))
                }
                Text(draft?.body ?: version?.body.orEmpty().ifBlank { "（正文为空）" }, style = writeBodyStyle())
            }
        }
    }, confirmButton = {
        Row {
            if (draft != null) {
                TextButton(onClick = { delete = true }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = { onDraft?.invoke(draft, true) }) { Text("追加到章末") }
            } else if (version != null) {
                TextButton(onClick = { onVersion?.invoke(version) }) { Text("恢复此版本") }
            } else {
                TextButton(onClick = close) { Text("关闭") }
            }
        }
    }, dismissButton = {
        if (selected != null) TextButton(onClick = back) { Text("返回") }
    })
    if (delete && draft != null) {
        ConfirmDelete("删除这份未采纳的草稿？", { delete = false }) { onDraft?.invoke(draft, false) }
    }
}
