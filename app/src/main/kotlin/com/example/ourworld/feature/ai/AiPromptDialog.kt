package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal data class WritingSettings(val world: String, val style: String) {
    // 仅在构造请求时合并。没有单独设过文风的旧副本继续使用原文。
    fun combined() = listOf(world, if (style.isBlank()) "" else "【文风】\n$style")
        .filter { it.isNotBlank() }.joinToString("\n\n")
}

internal class WritingEditor {
    var original by mutableStateOf<String?>(null)
    var text by mutableStateOf("")
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var saved by mutableStateOf(false)
    val dirty get() = original != null && text != original

    // 只有写入成功才离开页面或切换副本。
    fun save(scope: CoroutineScope, repository: CreativeRepository, style: Boolean, done: () -> Unit) {
        if (busy) return
        val value = text
        busy = true
        scope.launch {
            try {
                repository.saveWriting(style, value)
                original = value
                error = null
                saved = true
                done()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = aiError(e) }
            finally { busy = false }
        }
    }
}

@Composable
internal fun ColumnScope.WritingFields(editor: WritingEditor, repository: CreativeRepository, style: Boolean) {
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(editor, retry) {
        editor.error = null
        try {
            val fields = repository.writingSettings()
            editor.text = if (style) fields.style else fields.world
            editor.original = editor.text
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { editor.error = aiError(e) }
    }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        editor.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
            if (editor.original == null) TextButton(onClick = { retry++ }) { Text("重试") }
            else TextButton(onClick = {
                editor.text = editor.original.orEmpty()
                editor.error = null
            }) { Text("放弃本次修改") }
        }
        if (editor.original != null) {
            Text(if (style) "设定叙述视角、语言风格、节奏和对白习惯。" else "记录故事背景、时代、地点、阵营和世界规则。",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(value = editor.text, onValueChange = {
                if (it.length <= maxOf(12000, editor.text.length)) {
                    editor.text = it
                    editor.error = null
                    editor.saved = false
                }
            }, enabled = !editor.busy, minLines = 8, maxLines = 18,
                label = { Text(if (style) "写作文风" else "世界设定") },
                placeholder = { Text(if (style) "例如，用简短的对白推进情节，少用修饰语。" else "例如，海水淹没了旧城，人们靠渡船在屋顶间往来。") },
                modifier = Modifier.fillMaxWidth().testTag(if (style) "creative.style" else "creative.world"))
            Text(when {
                editor.dirty -> "切换页面或副本时自动保存"
                editor.saved -> "已保存，下次创作时生效"
                else -> "世界和文风一起用于当前副本的 AI 创作"
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        } else if (editor.error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
