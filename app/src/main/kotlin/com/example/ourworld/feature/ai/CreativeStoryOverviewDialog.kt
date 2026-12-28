package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun CreativeStoryOverviewDialog(
    repository: CreativeRepository,
    chapter: AiThread,
    replying: Boolean,
    scope: CoroutineScope,
    onClose: () -> Unit,
) {
    val generating by repository.storyGenerating.collectAsState()
    val changed by repository.overviewChanges.collectAsState()
    var enabled by remember(chapter.id){mutableStateOf(false)}
    var updating by remember(chapter.id) { mutableStateOf(false) }
    var status by remember(chapter.id) { mutableStateOf<StoryMemoryStatus?>(null) }
    var error by remember(chapter.id) { mutableStateOf<String?>(null) }

    suspend fun reload() {
        try {
            enabled=repository.autoOverview()
            status = repository.storyStatus(chapter.id)
            error = if (status == null) "找不到该会话" else null
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            error = "暂时无法读取会话概要"
        }
    }
    LaunchedEffect(repository, chapter.id, replying, generating,changed) { reload() }

    val data = status
    val entry = data?.chapter
    val busy = updating || generating?.thread == chapter.id
    val overviewPending = entry != null && entry.summaryEligible && !entry.overviewCurrent
    val totalPending = data?.totalCurrent == false
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("会话概要 · ${entry?.thread?.title ?: chapter.title}") },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy) item { LinearProgressIndicator() }
                error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
                if (entry != null) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("本会话概要", style = MaterialTheme.typography.titleSmall)
                            Text(when {
                                busy -> "正在生成剧情记忆…"
                                entry.completedRounds == 0 -> "暂无可生成概要的完整正文"
                                overviewPending -> entry.failure.ifBlank { "概要待更新，也可立即手动更新。完整正文仍保留在本机。" }
                                entry.failure.isNotBlank() -> entry.failure
                                data.totalCurrent -> "本章和截至本章的主线总结已更新"
                                else -> "本章概要已更新，可整理截至本章的主线总结"
                            })
                            if (entry.completedRounds > 0) Text(
                                "已覆盖 ${entry.coveredRounds} / ${entry.completedRounds} 轮完整正文",
                                style = MaterialTheme.typography.labelMedium,
                            )
                            if (entry.incompleteRounds > 0) Text(
                                "另有 ${entry.incompleteRounds} 轮中断或被截断",
                                style = MaterialTheme.typography.labelMedium,
                            )
                            PlotSummaryUsage(entry.overview,CHAPTER_TOKENS,"creative.plot.chapter.detail.usage")
                            if (entry.overview.isNotBlank()) SelectionContainer { Text(entry.overview) }
                        }
                    }
                    if (entry.completedRounds > 0) item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("截至本章的主线总结", style = MaterialTheme.typography.titleSmall)
                            if (!data.totalCurrent) Text(
                                if (entry.total.isBlank()) "还没有全文概要，可手动生成。"
                                else "当前显示的是上次生成的版本，切换到需要它的会话时会更新。",
                            )
                            PlotSummaryUsage(entry.total,STORY_TOTAL_TOKENS,"creative.plot.chapter.total.usage")
                            if (entry.total.isNotBlank()) SelectionContainer { Text(entry.total) }
                        }
                    }
                } else if (error == null) item { Text("正在读取概要…") }
            }
        },
        dismissButton = {
            TextButton(
                enabled = enabled && !replying && generating == null && !updating && (entry?.completedRounds ?: 0) > 0 &&
                    (overviewPending || totalPending),
                onClick = {
                    updating = true
                    scope.launch {
                        try {
                            repository.refreshStory(chapter.id, includeTotal = !overviewPending)
                            reload()
                        } catch (failure: Exception) {
                            if (failure is CancellationException) throw failure
                            error = "暂时无法更新会话概要"
                        } finally {
                            updating = false
                        }
                    }
                },
            ) { Text(if (overviewPending) "更新概要" else "更新主线总结") }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}
