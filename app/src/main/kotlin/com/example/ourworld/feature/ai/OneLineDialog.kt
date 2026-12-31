package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.write.translation.TranslationParagraph
import com.example.write.writeBodyStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun OneLineDialog(
    online: Boolean,
    ready: Boolean,
    toChapter: Boolean,
    load: suspend () -> StoryDraft?,
    checkpoint: suspend (StoryDraft) -> Unit,
    clear: suspend (legacy: Boolean) -> Unit,
    source: suspend (String) -> StorySource,
    validate: suspend (StoryDraft) -> Unit,
    generate: suspend (StoryPrompt) -> String,
    prepare: suspend (StoryDraft, Int) -> StorySegmentState? = { _, _ -> null },
    save: suspend (StoryDraft) -> Unit,
    onClose: (String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var seed by rememberSaveable { mutableStateOf("") }
    var rawTarget by rememberSaveable { mutableStateOf(STORY_DEFAULT.toString()) }
    var hiddenOld by rememberSaveable { mutableStateOf(false) }
    var draft by remember { mutableStateOf<StoryDraft?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var loadAttempt by remember { mutableStateOf(0) }
    var job by remember { mutableStateOf<Job?>(null) }
    var planning by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val current = draft
    val legacy = current != null && current.source == null
    val active = job != null
    val target = storyTarget(rawTarget)
    val valid = target != null
    val canStart = loaded && ready && !saving && !active && !legacy && (current != null || valid)

    // Opening the tool only reads the local checkpoint. Starting or resuming always takes a tap.
    LaunchedEffect(loadAttempt) {
        error = null
        try {
            draft = load()?.takeUnless { hiddenOld && it.source == null }
            loaded = true
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            error = "无法读取上次进度。请重试，不会覆盖原稿。"
        }
    }

    fun start() {
        if (job != null || !canStart) return
        focus.clearFocus()
        val requested = target
        error = null
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val initial = draft?.also { validate(it) } ?: run {
                    val words = requested ?: return@launch
                    val direction = seed.trim()
                    StoryDraft(direction, words, source = source(direction))
                }
                if (draft == null) withContext(NonCancellable) {
                    checkpoint(initial)
                    draft = initial
                }
                OneLineWriter(online, prepare = { segment, words ->
                    planning = true
                    try { prepare(segment, words) } finally { planning = false }
                }) { turn ->
                    validate(initial)
                    generate(turn)
                }.write(initial) { updated ->
                    withContext(NonCancellable) {
                        checkpoint(updated)
                        draft = updated
                    }
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                error = if (failure is StoryIssue) failure.message else aiError(failure)
            } finally {
                job = null
            }
        }
        job?.start()
    }

    fun finish(keep: Boolean) {
        val story = draft ?: return
        if (job != null || saving) return
        saving = true
        error = null
        discard = false
        scope.launch {
            var saved = false
            try {
                withContext(NonCancellable) {
                    if (keep) {
                        save(story)
                        saved = true
                    }
                    if (!keep || toChapter) clear(story.source == null)
                }
                onClose(when {
                    !keep -> null
                    toChapter -> "已送至章节草稿，返回编辑器即可预览。"
                    else -> "已接在当前会话末尾。"
                })
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (saved) onClose("作品已保存，但未能清除进度，请勿重复保存。")
                else error = if (failure is StoryIssue) failure.message else "暂时无法写入本机，已保留预览。"
            } finally {
                saving = false
            }
        }
    }

    fun dismiss() {
        if (saving) return
        if (job != null) job?.cancel() else onClose(null)
    }

    AlertDialog(
        onDismissRequest = ::dismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("一句话写作")
                if (current != null) {
                    val stage = when {
                        legacy -> "旧版预览"
                        current.finished -> "完成"
                        !active -> "已暂停"
                        planning -> "正在生成第 ${current.parts.size + 1} 段的角色状态"
                        else -> "正在写第 ${current.parts.size + 1} 段"
                    }
                    Text("$stage · ${current.count} / ${current.target} 汉字",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    LinearProgressIndicator(progress = { current.count.toFloat() / current.target }, modifier = Modifier.fillMaxWidth())
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 470.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!loaded) {
                    if (error == null) item { Text("读取本机进度…") }
                } else if (current == null) {
                    item {
                        OutlinedTextField(
                            value = seed, onValueChange = { seed = it }, enabled = !active,
                            label = { Text("接下来的方向（可选）") }, placeholder = { Text("让她想起上次分别时没说完的话。") },
                            minLines = 2, maxLines = 4, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    item {
                        OutlinedTextField(
                            value = rawTarget, onValueChange = { rawTarget = it }, enabled = !active,
                            label = { Text("新增字数") }, suffix = { Text("汉字") },
                            modifier = Modifier.fillMaxWidth(), singleLine = true, isError = target == null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            supportingText = { Text("1,000–30,000 的整数，不计标点。只计算这次续写的正文。") },
                        )
                    }
                } else {
                    item { Text(current.seed, style = MaterialTheme.typography.bodyMedium) }
                    if (legacy) item {
                        Text("这份旧预览按另起提纲生成，不能续接到原文。可复制留存。")
                        TextButton(onClick = { seed = current.seed; hiddenOld = true; draft = null }) { Text("按当前剧情重新续写") }
                    }
                }
                if (loaded && !legacy && current?.finished != true) item {
                    val route = when {
                        !ready -> "请先到「设置 → AI 配置」选择模型。"
                        online -> "API 模式：开始或继续后会多次发送所选副本的角色、概要和前文节选，可能产生费用。"
                        else -> "本机模式：仅在设备上分段生成，不会改用 API。"
                    }
                    Text(route, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (loaded) item {
                    Text(if (toChapter) "自动保留本机进度，确认后才送至当前章节草稿。"
                        else "自动保留本机进度，确认后才接在当前会话后，不改原文或输入草稿。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (current != null) {
                    if (!active) item {
                        TextButton(onClick = { discard = true }, enabled = !saving) { Text("放弃本次进度") }
                    }
                    if (current.outline.isNotEmpty()) item {
                        Text("旧提纲", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text(current.outline, style = MaterialTheme.typography.bodySmall)
                    }
                    if (current.parts.isNotEmpty()) item {
                        Text("正文预览", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    itemsIndexed(current.parts) { _, part ->
                        TranslationParagraph(part)
                    }
                }
            }
        },
        dismissButton = {
            if (!active) TextButton(onClick = ::dismiss, enabled = !saving) {
                Text(if (current == null) "取消" else "关闭")
            }
        },
        confirmButton = {
            when {
                active -> TextButton(onClick = { job?.cancel() }) { Text("暂停") }
                !loaded && error != null -> TextButton(onClick = { loadAttempt++ }) { Text("重试") }
                loaded -> {
                    if (current?.finished != true) TextButton(onClick = ::start, enabled = canStart) {
                        Text(if (current == null) "开始续写" else "继续续写")
                    }
                    if (current != null && !legacy && current.body.isNotEmpty()) {
                        TextButton(onClick = { finish(true) },
                            enabled = !saving) {
                            Text(if (toChapter) "送至本章草稿" else "接在会话末尾")
                        }
                    }
                }
            }
        },
    )
    if (discard) AlertDialog(
        onDismissRequest = { discard = false },
        title = { Text("放弃这次续写？") },
        text = { Text("清除本次生成进度和预览，已经保存的作品与对话不受影响。") },
        dismissButton = { TextButton(onClick = { discard = false }) { Text("取消") } },
        confirmButton = { TextButton(onClick = { finish(false) }) { Text("放弃") } },
    )
}
