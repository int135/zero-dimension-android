package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

@Composable
internal fun CreativeReferencesDialog(
    repository: CreativeRepository,
    thread: String?,
    generating: Boolean,
    onOverview: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var references by remember(thread) { mutableStateOf<List<CreativeReference>?>(null) }
    var upcoming by remember(thread) { mutableStateOf<AiThread?>(null) }
    var story by remember(thread) { mutableStateOf<StoryMemoryUse?>(null) }
    var storyUpdated by remember(thread) { mutableStateOf(false) }
    var error by remember(thread) { mutableStateOf(false) }
    LaunchedEffect(repository, thread, generating) {
        error = false
        // 保存的是已经送给模型的正文和版本，源会话后续编辑时此处仍可核对。
        try {
            references = thread?.let { repository.references(it) }.orEmpty()
            val used = thread?.let { repository.storyUsed(it) }
            story = used
            storyUpdated = used?.let {
                if (it.through.id.startsWith("shared:")) {
                    val current=repository.plotState()
                    "shared:${current.epoch}:${current.through}" != it.version || !current.current
                } else {
                val current = repository.storyStatus(it.through.id)
                current?.totalCurrent != true || current.chapter.totalKey != it.version
                }
            } ?: false
            upcoming = repository.previousChapter(thread)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            error = true
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("记忆引用") },
        text = {
            val recent = references
            when {
                error -> Text("暂时无法读取记忆引用", color = MaterialTheme.colorScheme.error)
                recent == null -> Text("正在读取记忆引用…")
                recent.isEmpty() && story == null -> {
                    val previous = upcoming
                    Text(when {
                        !repository.recallEnabled -> "这个副本的跨章节记忆已关闭，可在「记忆与状态」中开启。"
                        previous != null -> "下一次发送会读取截至「" + previous.title + "」的可用全文总结。回复后可在这里查看。"
                        else -> "暂无记忆引用。同一副本有前一章时，AI 会自动承接。"
                    })
                }
                else -> LazyColumn(Modifier.heightIn(max = 375.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    story?.let { used ->
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("最近一轮使用的全文总结", style = MaterialTheme.typography.titleSmall)
                                Text("截至「${used.through.title}」 · 版本 ${used.version.take(8)}",
                                    style = MaterialTheme.typography.labelMedium)
                                if (storyUpdated) Text("前文已有变动，这里保留该轮实际使用的版本。")
                                else if (!used.through.id.startsWith("shared:") && upcoming?.id != used.through.id) Text("本轮使用了较早的可用版本。")
                                SelectionContainer { Text(used.text) }
                            }
                        }
                    }
                    if (story == null && upcoming != null) item {
                        Text("这轮暂无已发送的全文总结。下方显示实际引用的原文片段。")
                    }
                    if (recent.isNotEmpty()) item {
                        Text("最近一轮使用的历史片段", style = MaterialTheme.typography.labelMedium)
                    }
                    items(recent) { reference ->
                        Column {
                            Text(reference.source.title, style = MaterialTheme.typography.titleSmall)
                            SelectionContainer { Text(reference.snippet) }
                        }
                    }
                }
            }
        },
        dismissButton = {
            val chapter = thread ?: upcoming?.id
            if (chapter != null) TextButton(onClick = { onOverview(chapter) }) {
                Text(if (thread == null) "查看前文概要" else "查看会话概要")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

