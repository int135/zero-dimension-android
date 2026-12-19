package com.example.write.translation

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.write.localai.LocalModels
import com.example.write.writeBodyStyle

// Both entry points use this device-local source. No creative API or model choice is consulted.
internal val LocalTranslationSource = staticCompositionLocalOf<TranslationUiSource?> { null }

@Composable
private fun rememberTranslationUi(original: String = ""): TranslationUi {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val source = LocalTranslationSource.current
    return remember(app, scope, source, original) {
        TranslationUi(source ?: LocalTranslationUiSource(app), scope, initialText = original)
    }
}

// Model import/selection is reachable only from the global Settings screen.
@Composable
internal fun TranslationModelSettings(onClose: () -> Unit) {
    val ui = rememberTranslationUi()
    val progress by ui.progress.collectAsState()
    val revision by LocalModels.changes.collectAsState()
    LaunchedEffect(ui, revision) { ui.reload() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) it.data?.data?.let(ui::importModel)
    }
    ModelChooser(ui, progress, onClose = onClose) {
        try {
            picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            })
        } catch (_: ActivityNotFoundException) {
            ui.filePickerUnavailable()
        }
    }
}

@Composable
internal fun ContextTranslationDialog(original: String, onClose: () -> Unit) {
    val ui = rememberTranslationUi(original)
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    val progress by ui.progress.collectAsState()
    LaunchedEffect(ui) { ui.reload() }
    val busy = ui.work != null
    val translating = ui.work == TranslationWork.TRANSLATING
    val model = ui.models?.selected
    var copied by remember(ui.result) { mutableStateOf(false) }
    fun close() {
        ui.cancel()
        onClose()
    }
    AlertDialog(
        onDismissRequest = ::close,
        title = { Text("翻译") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TranslationDirection.entries.forEach { direction ->
                        FilterChip(
                            selected = ui.direction == direction,
                            enabled = !busy,
                            onClick = { ui.changeDirection(direction) },
                            label = { Text(if (direction == TranslationDirection.ZH_TO_EN) "简中 → 英语" else "英语 → 简中") },
                        )
                    }
                }
                val note = when {
                    ui.models?.supported == false -> "此设备不支持本机 LiteRT-LM 推理。"
                    model != null -> "本机 · ${model.name}"
                    busy -> "正在读取本机翻译模型…"
                    else -> "请在设置 → 本机翻译模型中选择模型。"
                }
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (translating) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(progress ?: "正在准备本机模型…", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall)
                }
                val problem = ui.problem ?: if (original.length > TRANSLATION_TEXT_LIMIT)
                    "本段超过 $TRANSLATION_TEXT_LIMIT 字符，请分段翻译。" else null
                problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Column(
                    Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (ui.result.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("译文", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            TextButton(onClick = {
                                clipboard?.setPrimaryClip(ClipData.newPlainText("译文", ui.result))
                                copied = clipboard != null
                            }) { Text(if (copied) "已复制" else "复制") }
                        }
                        SelectionContainer(Modifier.fillMaxWidth()) {
                            Text(ui.result, Modifier.testTag("translation.output"), style = writeBodyStyle())
                        }
                    } else {
                        Text("原文", style = MaterialTheme.typography.labelMedium)
                        SelectionContainer(Modifier.fillMaxWidth()) {
                            Text(original, Modifier.testTag("translation.original"), style = writeBodyStyle())
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = ::close) { Text("关闭") } },
        confirmButton = {
            if (translating) TextButton(ui::cancel) { Text("停止") }
            else TextButton(ui::translate, enabled = ui.mayTranslate, modifier = Modifier.testTag("translation.run")) {
                Text(if (ui.result.isEmpty()) "翻译" else "重新翻译")
            }
        },
    )
}

// The reader shares the same native, single-paragraph selection as a chat bubble.
@Composable
internal fun TranslationParagraph(
    text: String,
    modifier: Modifier = Modifier,
    style: androidx.compose.ui.text.TextStyle = writeBodyStyle(),
    onTap: (() -> Unit)? = null,
) {
    SelectableBody(text, modifier.fillMaxWidth(), style = style, onShortTap = onTap)
}

private val ParagraphSeparators = Regex("\\r?\\n[ \\t]*\\r?\\n(?:[ \\t]*\\r?\\n)*")
internal fun translationParagraphs(text: String): List<String> =
    text.split(ParagraphSeparators).filter { it.isNotBlank() }

@Composable
private fun ModelChooser(ui: TranslationUi, progress: String?, onClose: () -> Unit, onImport: () -> Unit) {
    val models = ui.models
    val busy = ui.work != null
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("本机翻译模型") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (models?.supported == false) {
                    Text("此设备不支持本机 LiteRT-LM 推理。")
                } else if (models?.choices.isNullOrEmpty() && ui.work != TranslationWork.READING) {
                    Text("导入支持中英翻译的 .litertlm 模型。")
                }
                LazyColumn(Modifier.heightIn(max = 350.dp).selectableGroup()) {
                    items(models?.choices.orEmpty(), key = { it.id }) { choice ->
                        val selected = models?.selectedId == choice.id
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(
                            selected, enabled = !busy && models?.supported == true, role = Role.RadioButton,
                            onClick = { ui.select(choice.id) },
                        ), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected, onClick = null)
                            Column(Modifier.padding(start = 8.dp)) {
                                Text(choice.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(if (choice.sharedWithWriting) "复用写作模型" else "翻译专用",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                progress?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                ui.problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        dismissButton = {
            if (ui.work == TranslationWork.IMPORTING) TextButton(ui::cancel) { Text("取消导入") }
            else TextButton(onClose, enabled = !busy) { Text("关闭") }
        },
        confirmButton = {
            TextButton(onClick = onImport, enabled = !busy && models?.supported == true,
                modifier = Modifier.testTag("translation.import")) { Text("导入文件") }
        },
    )
}
