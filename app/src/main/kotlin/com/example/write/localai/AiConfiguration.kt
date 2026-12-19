package com.example.write.localai

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.ourworld.core.data.ApiError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AiConfigurationSheet(onClose: () -> Unit) {
    var busy by remember { mutableStateOf(false) }
    val state = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { next -> next != SheetValue.Hidden || !busy },
    )
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = { if (!busy) onClose() }, sheetState = state) {
        AiConfigurationScreen(
            onBack = { scope.launch { state.hide(); if (!state.isVisible) onClose() } },
            onBusy = { busy = it },
        )
    }
}

@Composable
internal fun AiConfigurationScreen(onBack: () -> Unit, onBusy: (Boolean) -> Unit = {}) {
    val app = LocalContext.current.applicationContext
    val revision by AiSettings.changes.collectAsState()
    val current = remember(revision) { AiSettings.read(app) }
    val localRevision by LocalModels.changes.collectAsState()
    val library by produceState<LocalModels.Library?>(null, app, localRevision) {
        value = LocalModels.options(app)
    }
    val apiModels = remember(current) { AiSettings.savedModels(app, current) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var apiTab by rememberSaveable { mutableStateOf(current.enabled) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography

    fun progress(value: Boolean) {
        busy = value
        onBusy(value)
    }

    fun save(task: suspend () -> Unit) {
        if (busy) return
        progress(true)
        error = null
        scope.launch {
            try {
                task()
                progress(false)
                onBack()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                error = (failure as? ApiError)?.message ?: "无法安全保存密钥，请检查设备安全设置后再试。"
            } finally {
                progress(false)
            }
        }
    }

    Column(Modifier.fillMaxWidth().imePadding()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("AI 配置", Modifier.weight(1f), style = type.titleLarge)
                TextButton(onClick = onBack, enabled = !busy, modifier = Modifier.testTag("model.back")) { Text("返回") }
            }
            // 顶部始终显示实际生效的配置，下面的管理页签不会切换模型。
            val active = if (current.enabled) current.model else library?.selected?.info?.name
            Surface(
                onClick = { choosing = true }, enabled = !busy && library != null,
                modifier = Modifier.fillMaxWidth().testTag("ai.choose"),
                color = colors.surfaceContainer, shape = MaterialTheme.shapes.large,
            ) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(if (current.enabled) "当前创作模型 · API" else "当前创作模型 · 本机",
                            style = type.labelMedium, color = colors.onSurfaceVariant)
                        Text(active ?: if (library == null) "读取中…" else "未选择模型",
                            style = type.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Text("选择模型", style = type.labelLarge, color = colors.primary)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(!apiTab, { apiTab = false; error = null }, { Text("本机模型") },
                    modifier = Modifier.testTag("ai.local"), enabled = !busy)
                FilterChip(apiTab, { apiTab = true; error = null }, { Text("API") },
                    modifier = Modifier.testTag("ai.api"), enabled = !busy)
            }
            if (!apiTab && current.enabled && library?.selected == null) Button(
                onClick = { save { AiSettings.offline(app) } }, enabled = !busy, modifier = Modifier.fillMaxWidth(),
            ) { Text("切回离线") }
            error?.let { Text(it, color = colors.error, style = type.bodySmall) }
        }
        if (!apiTab) {
            LocalModelScreen(onBack, ::progress, showHeader = false)
        } else {
            var address by remember(current) { mutableStateOf(current.address) }
            var model by remember(current) { mutableStateOf(current.model) }
            // Never store typed credentials in saved instance state, nor reveal a saved key.
            var secret by remember(current) { mutableStateOf("") }
            var confirmForget by remember(current) { mutableStateOf(false) }
            val reuse = current.sameService(address)
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = address, onValueChange = {
                        // A newly typed credential must never follow an edited destination.
                        if (address != it) secret = ""
                        address = it; error = null
                    },
                    label = { Text("API 地址") }, placeholder = { Text("https://example.com/v1") },
                    singleLine = true, enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth().testTag("ai.address"),
                )
                OutlinedTextField(
                    value = model, onValueChange = { model = it; error = null },
                    label = { Text("模型名") }, placeholder = { Text("填写服务商的模型 ID") },
                    singleLine = true, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().testTag("ai.model"),
                )
                OutlinedTextField(
                    value = secret, onValueChange = { secret = it; error = null },
                    label = { Text("API 密钥") }, singleLine = true, enabled = !busy,
                    placeholder = { Text(if (reuse) "已加密保存，留空不更换" else if (current.hasKey) "地址已更换，请输入对应密钥" else "粘贴此服务的密钥") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("ai.key"),
                )
                Text("支持兼容 Chat Completions 的 HTTPS 地址。保存不联网；生成时会向所选服务发送相关内容，可能产生费用。",
                    style = type.bodySmall, color = colors.onSurfaceVariant)
                Button(
                    onClick = { save { AiSettings.enable(app, address, model, secret); secret = "" } },
                    enabled = !busy && address.isNotBlank() && model.isNotBlank() && (reuse || secret.isNotBlank()),
                    modifier = Modifier.fillMaxWidth().testTag("ai.enable"),
                ) { Text(if (current.enabled) "保存 API 配置" else "保存并启用 API") }
                if (current.hasKey) TextButton(
                    onClick = { confirmForget = true }, enabled = !busy, modifier = Modifier.testTag("ai.forget"),
                ) { Text("清除密钥并切回离线", color = colors.error) }
                if (confirmForget) AlertDialog(
                    onDismissRequest = { confirmForget = false },
                    title = { Text("清除已保存的 API 密钥？") },
                    text = { Text("将切回本机模型，以后使用 API 时需要重新填写配置。") },
                    dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("取消") } },
                    confirmButton = { TextButton(onClick = {
                        confirmForget = false
                        save { AiSettings.offline(app, forget = true); secret = "" }
                    }) { Text("确认清除", color = colors.error) } },
                )
            }
        }
    }
    if (choosing) library?.let { local ->
        ModelPicker(current, local, apiModels,
            close = { choosing = false },
            configure = { remote -> choosing = false; apiTab = remote; error = null },
            apply = { choice ->
                choosing = false
                save {
                    if (choice.localId != null) {
                        LocalModels.select(app, choice.localId)
                        if (current.enabled) AiSettings.offline(app)
                    } else {
                        // 使用已保存、绑定同一地址的密钥。切换不发送请求。
                        AiSettings.enable(app, current.address, choice.name, "")
                    }
                }
            })
    }
}

private data class ModelChoice(val name: String, val detail: String, val localId: String? = null)

@Composable
private fun ModelPicker(
    profile: AiProfile, library: LocalModels.Library, apiModels: List<String>,
    close: () -> Unit, configure: (Boolean) -> Unit, apply: (ModelChoice) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val options = remember(library,profile) {
        library.models.map {
            ModelChoice(it.info.name, "本机 · " + it.info.bytes / 1048576 + " MiB", it.id)
        } + apiModels.map { ModelChoice(it, "API · " + profile.address) }
    }
    val active = options.find {
        if (profile.enabled) it.localId == null && it.name == profile.model
        else it.localId != null && it.localId == library.selectedId
    }
    var selected by remember(options, active) { mutableStateOf(active) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("选择创作模型") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Column(Modifier.selectableGroup()) {
                    for (item in options) {
                        val picked = item == selected
                        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp)
                            .testTag("ai.option." + (item.localId ?: item.name))
                            .selectable(picked, role = Role.RadioButton, onClick = { selected = item })
                            .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(picked, onClick = null)
                            Column(Modifier.weight(1f)) {
                                Text(item.name, style = type.titleSmall, color = if (picked) colors.primary else colors.onSurface)
                                Text(item.detail, style = type.bodySmall, color = colors.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (options.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = 8.dp))
                if (library.models.isEmpty()) TextButton(onClick = { configure(false) }) { Text("去导入本机模型") }
                TextButton(onClick = { configure(true) }) { Text(if (profile.hasKey) "设置其他 API 模型" else "去配置 API") }
                if (selected != null && selected?.localId == null) {
                    Text("生成时会向该服务发送相关内容，可能产生费用。", style = type.bodySmall)
                }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
        confirmButton = {
            TextButton(onClick = { selected?.let(apply) }, enabled = selected != null && selected != active,
                modifier = Modifier.testTag("ai.use")) { Text("使用此模型") }
        },
    )
}
