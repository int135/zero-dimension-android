package com.example.write.workspace

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import com.example.write.writeBodyStyle
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.write.localai.AiSettings
import com.example.write.localai.WritingAssistant
import com.example.write.localai.WritingMode
import kotlinx.coroutines.CancellationException
import com.example.write.localai.writingPrompt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Only an explicit acceptance changes the editor. A rewrite operates on the captured selection,
 * never on a guess at which paragraph the user was referring to. Reviews are read-only.
 */
@Composable
internal fun AssistantDialog(
    book: Book, chapter: Chapter, previous: Chapter?, selection: TextRange,
    onClose: () -> Unit, onApply: (ManuscriptText) -> Unit, onKeep: (String) -> Unit
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val revision by AiSettings.changes.collectAsState()
    val api = remember(revision) { AiSettings.read(context).enabled }
    val start = selection.min.coerceIn(0, chapter.body.length)
    val end = selection.max.coerceIn(start, chapter.body.length)
    val selected = remember(chapter.body, start, end) { chapter.body.substring(start, end) }
    var mode by remember { mutableStateOf(if (selected.isBlank()) WritingMode.CONTINUE else WritingMode.REWRITE) }
    val contextText = remember(book, chapter, previous, mode) {
        val narrow = mode == WritingMode.REWRITE // also reserve space for the selection’s two neighbours
        buildString {
            if (book.description.isNotBlank()) appendLine("作品简介：${book.description.take(if (narrow) 120 else 200).dropLastWhile { it.isHighSurrogate() }}")
            if (previous != null) {
                appendLine("上一章：${previous.title.take(48).dropLastWhile { it.isHighSurrogate() }}")
                if (previous.outline.isNotBlank()) appendLine("上章提纲：${previous.outline.take(if (narrow) 120 else 220).dropLastWhile { it.isHighSurrogate() }}")
                appendLine("上章结尾：${previous.body.takeLast(if (narrow) 160 else 320).dropWhile { it.isLowSurrogate() }}")
            }
            if (chapter.outline.isNotBlank()) appendLine("本章提纲：${chapter.outline.take(if (narrow) 220 else 320).dropLastWhile { it.isHighSurrogate() }}")
        }
    }
    var instruction by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var complete by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    val preflight = when {
        instruction.length > 1000 -> "写作要求最多 1000 字符，请缩短后重试。"
        mode == WritingMode.REWRITE && selected.isBlank() -> "请返回正文，长按选中要润色的段落。"
        mode == WritingMode.REVIEW && selected.isBlank() && chapter.body.isBlank() -> "请先写下正文，再检查情节。"
        (mode == WritingMode.REVIEW || mode == WritingMode.REWRITE) &&
            (if (selected.isBlank()) chapter.body.length else selected.length) > 3500 ->
            "请返回正文，选取不超过 3500 字符的段落。"
        else -> null
    }

    fun reset() {
        output = ""
        error = null
        complete = false
    }

    // The expandable preview and the actual model call use the same prompt builder.
    val input = if (mode == WritingMode.REWRITE || (mode == WritingMode.REVIEW && selected.isNotBlank()))
        selected else chapter.body
    val anchors = remember(mode, chapter.body, start, end) {
        if (mode == WritingMode.REWRITE) {
            val before = chapter.body.substring((start - 200).coerceAtLeast(0), start).dropWhile { it.isLowSurrogate() }
            val after = chapter.body.substring(end, (end + 200).coerceAtMost(chapter.body.length)).dropLastWhile { it.isHighSurrogate() }
            "\n选段之前：$before\n选段之后：$after"
        } else ""
    }
    var showSource by remember(mode) { mutableStateOf(false) }

    fun generate() {
        if (running || preflight != null) return
        reset()
        showSource = false
        running = true
        job = scope.launch {
            try {
                val stream = WritingAssistant.generate(
                    context, mode, "${book.title} · ${chapter.title}", input, contextText + anchors, instruction
                )
                stream.collect { delta -> output += delta }
                if (output.isBlank()) error = "模型未生成内容，请调整写作要求后重试。" else complete = true
            } catch (e: CancellationException) {
                error = "已停止，未修改原稿。"
                throw e
            } catch (e: Exception) {
                error = e.workspaceMessage()
            } finally {
                running = false
            }
        }
    }

    fun close() {
        job?.cancel()
        onClose()
    }

    fun apply() {
        if (!complete || running) return
        val value = output.trim()
        try {
            val next = when (mode) {
                WritingMode.CONTINUE -> ManuscriptText(Manuscript.insert(chapter.body, value), chapter.outline, false)
                WritingMode.REWRITE -> {
                    require(selected.isNotBlank()) { "请先在正文中选中要润色的内容" }
                    ManuscriptText(chapter.body.replaceRange(start, end, value), chapter.outline, false)
                }
                WritingMode.OUTLINE -> ManuscriptText(
                    chapter.body, Manuscript.insert(chapter.outline, value), chapter.finished
                )
                WritingMode.REVIEW -> return
            }
            Manuscript.validate(next.body, next.outline)
            onApply(next)
        } catch (e: Exception) {
            error = e.workspaceMessage()
        }
    }

    Dialog(onDismissRequest = ::close,
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = ::close) { Text("返回") }
                    Text("写作助手", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(WritingMode.entries.toList(), key = { it.name }) { item ->
                        FilterChip(selected = item == mode, enabled = !running,
                            onClick = { if (mode != item) { mode = item; reset() } },
                            label = { Text(item.title) })
                    }
                }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(when (mode) {
                        WritingMode.CONTINUE -> "长章会选取前文线索，保留连续章末。确认后才追加到正文。"
                        WritingMode.REWRITE -> if (selected.isBlank()) "润色仅作用于选段，不会改动其他段落。" else
                            "仅替换已选的 ${Manuscript.words(selected)} 字。"
                        WritingMode.OUTLINE -> "生成情节与伏笔建议，确认后追加到提纲，原有内容不变。"
                        WritingMode.REVIEW -> "${if (selected.isBlank()) "检查本章" else "检查选段"}的情节与人物一致性，不会改动原稿。"
                    }, style = MaterialTheme.typography.bodyMedium)
                    if (selected.isNotBlank() && (mode == WritingMode.REVIEW || mode == WritingMode.REWRITE)) {
                        Text(selected, maxLines = 5, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedTextField(instruction, { value -> instruction = value },
                        Modifier.fillMaxWidth(), readOnly = running,
                        label = { Text("写作要求（可选）") }, minLines = 2, maxLines = 5)
                    if (preflight != null) Text(preflight, color = MaterialTheme.colorScheme.error)
                    if (!running && preflight == null) {
                        TextButton(onClick = { showSource = !showSource }, modifier = Modifier.testTag("workspace.source")) {
                            Text(if (showSource) "收起本轮取材" else "查看本轮取材")
                        }
                        if (showSource) key(mode, instruction, contextText, input, anchors) {
                            val source by produceState<String?>(null) {
                                delay(180)
                                value = withContext(Dispatchers.Default) {
                                    writingPrompt(mode, book.title + " · " + chapter.title,
                                        input, contextText + anchors, instruction).last().text
                                }
                            }
                            Surface(color = MaterialTheme.colorScheme.surfaceContainer,
                                shape = MaterialTheme.shapes.medium) {
                                SelectionContainer {
                                    Text(source ?: "正在整理原文…", modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                    if (running) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        TextButton(onClick = { job?.cancel() }) { Text("停止生成") }
                    } else {
                        FilledTonalButton(onClick = ::generate,
                            enabled = preflight == null,
                            modifier = Modifier.testTag("workspace.generate")) {
                            Text(when {
                                api && output.isEmpty() -> "通过 API 生成"
                                api -> "通过 API 重新生成"
                                output.isEmpty() -> "在本机生成"
                                else -> "重新生成"
                            })
                        }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (output.isNotEmpty()) {
                        HorizontalDivider()
                        SelectionContainer { Text(output, style = writeBodyStyle(MaterialTheme.typography.bodyLarge)) }
                    }
                }
                if (complete && !running && mode != WritingMode.REVIEW) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        if (mode == WritingMode.CONTINUE || mode == WritingMode.REWRITE) {
                            TextButton(onClick = { onKeep(output) }) { Text("存为待采纳") }
                        }
                        Button(onClick = ::apply, modifier = Modifier.testTag("workspace.apply")) {
                            Text(when (mode) {
                                WritingMode.CONTINUE -> "追加到章末"
                                WritingMode.REWRITE -> "替换选段"
                                WritingMode.OUTLINE -> "追加到提纲"
                                WritingMode.REVIEW -> "完成"
                            })
                        }
                    }
                }
            }
        }
    }
}

