package com.example.write.localai

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.core.data.LocalModelMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun LocalModelScreen(onBack: () -> Unit, onBusy: (Boolean) -> Unit = {}, showHeader: Boolean = true) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val revision by LocalModels.changes.collectAsState()
    var library by remember { mutableStateOf(LocalModels.Library(emptyList(),null)) }
    var work by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<LocalModels.Installed?>(null) }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    var sample by remember { mutableStateOf("") }
    LaunchedEffect(revision) { library = LocalModels.options(app) }

    fun runTask(initial: String, task: suspend () -> Unit) {
        if (work != null) return
        sample = ""
        error = false
        status = initial
        onBusy(true)
        val pending = scope.launch(start = CoroutineStart.LAZY) {
            try {
                task()
            } catch (cancel: CancellationException) {
                status = "已取消"
                throw cancel
            } catch (failure: Throwable) {
                error = true
                status = if (failure is IllegalArgumentException && failure.message?.firstOrNull()?.let {
                        it in '\u4e00'..'\u9fff'
                    } == true
                ) failure.message.orEmpty() else LocalModels.errorText(failure)
            } finally {
                work = null
                onBusy(false)
            }
        }
        work = pending
        pending.start()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runTask("正在读取模型…") {
            LocalModels.importDocument(app, uri) { status = it }
            status = "已导入，可在「选择模型」中切换。"
        }
    }
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val ready = LocalModels.supported && work == null
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showHeader) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("本机模型", Modifier.weight(1f), style = type.titleLarge)
            TextButton(onClick = onBack, enabled = work == null, modifier = Modifier.testTag("model.back")) { Text("返回") }
        }
        Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // 本机试写和全局生效的模型分开显示，移除操作绑定文件 ID。
                if (library.models.isEmpty()) {
                    Text("尚未导入模型", style = type.titleMedium)
                    Text("导入 .litertlm 文件即可离线使用 AI，无需密钥。", style = type.bodyMedium,
                        color = colors.onSurfaceVariant)
                }
                for (model in library.models) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(model.info.name, style = type.titleSmall)
                            val suffix = if (library.selectedId == model.id) " · 本机试写" else ""
                            Text("${model.info.bytes / 1048576} MiB$suffix", style = type.bodySmall,
                                color = colors.onSurfaceVariant)
                        }
                        TextButton(onClick = { confirm = model }, enabled = work == null,
                            modifier = Modifier.testTag("model.remove." + model.id)) {
                            Text("移除", color = colors.error)
                        }
                    }
                }
                if (!LocalModels.supported) {
                    Text("此设备不支持端侧推理，需要 arm64-v8a 或 x86_64。", color = colors.error)
                }
                Button(onClick = { picker.launch(arrayOf("*/*")) }, enabled = ready,
                    modifier = Modifier.fillMaxWidth()) {
                    Text(if (library.models.isEmpty()) "导入模型" else "添加本机模型")
                }
                if (library.selected != null) {
                    OutlinedButton(onClick = {
                        runTask("正在试写…") {
                            LocalModelClient(app, localOnly = true).reply(
                                listOf(LocalModelMessage("user", "用一句中文描写一场春雨。")),
                                maxOutputTokens = 96,
                            ).collect { sample += it }
                            status = "试写完成"
                        }
                    }, enabled = ready, modifier = Modifier.fillMaxWidth()) { Text("试写一句") }
                }
                if (work != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (status.isNotEmpty()) Text(status, style = type.bodyMedium,
                    color = if (error) colors.error else colors.onSurfaceVariant)
                if (work != null) TextButton(onClick = { work?.cancel() }) { Text("取消") }
                if (sample.isNotEmpty()) Text(sample, style = type.bodyLarge)
            }
        }
        TextButton(onClick = { showHelp = !showHelp }) {
            Text(if (showHelp) "收起说明" else "如何选择模型？")
        }
        if (showHelp) {
            Text(
                "请选择可信来源的 .litertlm 文本指令模型，建议支持中文和 CPU。不能直接导入 GGUF 或 .task 文件。",
                style = type.bodyMedium, color = colors.onSurfaceVariant,
            )
            Text(
                "模型会复制到应用内，导入时请留在本页。添加模型会保留之前的文件，可在上方「选择模型」中切换。",
                style = type.bodyMedium, color = colors.onSurfaceVariant,
            )
        }
    }
    val target = confirm ?: return
    AlertDialog(
        onDismissRequest = { confirm = null },
        title = { Text("移除本机模型？") },
        text = { Text("将移除「${target.info.name}」的应用内副本。如果翻译也使用这个文件，移除后需要重新选择翻译模型。原文件和作品不受影响。") },
        confirmButton = {
            TextButton(onClick = {
                confirm = null
                runTask("等待正在进行的创作结束…") {
                    LocalModels.remove(app, target.id)
                    status = "已移除模型副本"
                }
            }) { Text("移除", color = colors.error) }
        },
        dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalModelSheet(onClose: () -> Unit) {
    var busy by remember { mutableStateOf(false) }
    val state = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { next -> next != SheetValue.Hidden || !busy },
    )
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = { if (!busy) onClose() }, sheetState = state) {
        LocalModelScreen(
            onBack = { scope.launch { state.hide(); if (!state.isVisible) onClose() } },
            onBusy = { busy = it },
        )
    }
}
