package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AiPromptDialog(repository: CreativeRepository, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var prompt by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(true) }
    var retry by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    fun report(failure: Exception) {
        if (failure is CancellationException) throw failure
        error = aiError(failure)
    }
    LaunchedEffect(repository, retry) {
        busy = true
        error = null
        try {
            prompt = repository.prompt()
        } catch (failure: Exception) {
            report(failure)
        } finally {
            busy = false
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("世界观与文风") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val current = prompt
                if (current != null) {
                    Text("可填写世界观、叙事视角和文风，下次发送时生效。")
                    OutlinedTextField(
                        value = current,
                        onValueChange = { if (it.length <= 12000) prompt = it },
                        enabled = !busy,
                        label = { Text("共用设定") },
                        minLines = 3,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else if (busy) {
                    Text("正在读取提示词…")
                } else {
                    TextButton(onClick = { retry++ }) { Text("重试") }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("关闭") } },
        confirmButton = {
            TextButton(enabled = !busy && prompt != null, onClick = {
                val text = prompt ?: return@TextButton
                busy = true
                error = null
                scope.launch {
                    try {
                        repository.savePrompt(text)
                        onDismiss()
                    } catch (failure: Exception) {
                        report(failure)
                    } finally {
                        busy = false
                    }
                }
            }) { Text("保存") }
        },
    )
}
