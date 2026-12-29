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
    val plotChanged by repository.plotChanges.collectAsState()
    val running by repository.plotRunning.collectAsState()
    val syncing = repository.copyId in running
    var enabled by remember(repository, chapter.id) { mutableStateOf<Boolean?>(null) }
    var pendingPlot by remember(repository, chapter.id) { mutableStateOf<PlotCoverage?>(null) }
    var actionError by remember(repository, chapter.id) { mutableStateOf<String?>(null) }
    var updating by remember(chapter.id) { mutableStateOf(false) }
    var status by remember(chapter.id) { mutableStateOf<StoryMemoryStatus?>(null) }
    var error by remember(chapter.id) { mutableStateOf<String?>(null) }

    suspend fun reload() {
        try {
            enabled=repository.autoOverview()
            status = repository.storyStatus(chapter.id)
            pendingPlot = repository.pendingChapterPlot(chapter.id)
            error = if (status == null) "找不到该会话" else null
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            error = "暂时无法读取会话概要"
        }
    }
    // Automatic updates write the shared plot, not storyGenerating. Observe that commit, too.
    LaunchedEffect(repository, chapter.id, replying, generating, changed, plotChanged, syncing) { reload() }

    val data = status
    val entry = data?.chapter
    val busy = updating || generating?.thread == chapter.id
    val overviewPending = entry != null && entry.summaryEligible && !entry.overviewCurrent
    val totalPending = data?.totalCurrent == false
    val ready = !replying && generating == null && !updating && !syncing && error == null &&
        entry != null && entry.completedRounds > 0
    val offerShared = enabled == true && pendingPlot != null
    val scopedLabel = if (overviewPending) "仅更新本章" else "更新主线总结"
    fun perform(shared: Boolean = false, work: suspend () -> Boolean) {
        if (!ready || updating) return
        updating = true
        actionError = null
        scope.launch {
            try {
                val ok = work()
                reload()
                if (!ok) {
                    val cause = if (shared) repository.plotCoverage().issue?.label
                        else status?.chapter?.failure?.takeIf { it.isNotBlank() }
                    actionError = cause ?: "本次整理未完成，已有正文和上次有效概要均已保留。"
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                actionError = "暂时无法更新概要，请重试。"
            } finally {
                updating = false
            }
        }
    }
    fun updateScoped() = perform {
        // Historical summaries stop at the selected chapter. Never inject the current copy's whole plot here.
        repository.refreshStory(chapter.id, includeTotal = !overviewPending)
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("会话概要 · ${entry?.thread?.title ?: chapter.title}") },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy || syncing) item { LinearProgressIndicator() }
                actionError?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
                error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
                if (entry != null) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("本会话概要", style = MaterialTheme.typography.titleSmall)
                            Text(when {
                                enabled == false -> "本副本的剧情概要已关闭，不会生成或发送。开启后会开始整理待处理的完整剧情。" +
                                    if (repository.online) "使用当前 API，可能产生费用。" else ""
                                busy -> "正在更新概要…"
                                syncing -> "正在整理本副本剧情，完成后这里会自动刷新。"
                                replying -> "请等当前正文写完，再更新概要。"
                                generating != null -> "正在更新其他章节的概要，请稍后。"
                                entry.completedRounds == 0 -> "暂无可生成概要的完整正文"
                                overviewPending -> entry.failure.ifBlank { "本章概要待更新，完整正文仍保留在本机。" }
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
                    if (offerShared && entry.completedRounds > 0) item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("本章有尚未计入全文的剧情。补全会按顺序整理本副本所有待处理的章节和场景。" +
                                if (repository.online) "可能产生 API 费用。" else "",
                                style = MaterialTheme.typography.bodySmall)
                            pendingPlot?.issue?.label?.takeIf { it != actionError && !syncing }?.let {
                                Text(it, color = MaterialTheme.colorScheme.error)
                            }
                            if (overviewPending || totalPending) TextButton(enabled = ready, onClick = { updateScoped() }) {
                                Text(scopedLabel)
                            }
                        }
                    }
                    if (!repository.recallEnabled && entry.completedRounds > 0) item {
                        Text("若要让下一章引用前章剧情，请在「编辑副本」开启「记住副本内其他会话」。",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (entry.completedRounds > 0) item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("截至本章的主线总结", style = MaterialTheme.typography.titleSmall)
                            if (!data.totalCurrent) Text(
                                if (entry.total.isBlank()) "暂无截至本章的主线总结。"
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
                enabled = ready && enabled != null && (enabled == false || offerShared || overviewPending || totalPending),
                onClick = {
                    when {
                        enabled == false -> perform {
                            repository.setAutoOverview(true, catchUp = true)
                            true
                        }
                        offerShared -> perform(shared = true) { repository.refreshSharedPlot() }
                        else -> updateScoped()
                    }
                },
            ) { Text(if (enabled == false) "开启剧情概要" else if (offerShared) "补全副本概要" else scopedLabel) }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}
