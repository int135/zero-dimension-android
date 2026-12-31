package com.example.ourworld.feature.ai

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.ourworld.core.data.PublicReplyObservation
import com.example.ourworld.feature.ai.state.STATE_PLAN_RECEIVE_LIMIT

/** One current-stage public response, UI memory only. Null means no available public content. */
internal data class StateJsonDiagnostic(
    val raw: String?,
    val finishReason: String?,
    val http: Int?,
    val accepted: Boolean,
    val status: String,
    val observedChars: Long,
    val prefixOnly: Boolean,
    val offstage: Set<String> = emptySet(),
)

/** A short-lived transport observer. Never includes request bodies, provider error bodies or reasoning fields.
 * The same existing state receive limit bounds the displayed prefix on oversized replies. */
internal class StateJsonCapture {
    private val content = StringBuilder()
    private var present = false
    private var observedChars = 0L
    private var finishReason: String? = null
    private var http: Int? = null

    @Synchronized
    fun observe(event: PublicReplyObservation) {
        when (event) {
            is PublicReplyObservation.Delta -> append(event.text)
            is PublicReplyObservation.Snapshot -> {
                // Ignore an empty final snapshot following actual public deltas.
                // A non-empty full snapshot is the provider's latest complete public field.
                if (!present || event.text.isNotEmpty()) {
                    content.clear()
                    observedChars = 0L
                    append(event.text)
                }
            }
            is PublicReplyObservation.Finish -> finishReason = event.reason.takeIf {
                it in setOf("stop", "length", "tool_calls", "function_call", "content_filter")
            } ?: "其他结束标记"
            is PublicReplyObservation.Http -> http = event.status
        }
    }

    private fun append(text: String) {
        present = true
        observedChars += text.length
        val count = minOf(text.length, STATE_PLAN_RECEIVE_LIMIT - content.length)
        if (count > 0) content.append(text, 0, count)
    }

    @Synchronized
    fun result(status: String, accepted: Boolean) = StateJsonDiagnostic(
        if (present) content.toString() else null, finishReason, http, accepted, status,
        observedChars, observedChars > content.length,
    )
}

/** Bound to a single Chat composition. Revocation prevents a late reply restoring cleared data. */
internal class StateJsonSession {
    private var epoch = 0L
    var latest by mutableStateOf<StateJsonDiagnostic?>(null)
        private set
    var opened by mutableStateOf(false)
        private set

    fun clear() {
        epoch++
        opened = false
        latest = null
    }
    fun begin(): Long {
        clear()
        return epoch
    }
    fun record(request: Long, result: StateJsonDiagnostic) {
        if (request == epoch) latest = result
    }
    fun show() { if (latest != null) opened = true }
    fun close() { opened = false }
}

@Composable
internal fun StateJsonDialog(result: StateJsonDiagnostic, onClose: () -> Unit) {
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    var copied by remember(result) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("本轮状态 JSON") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("这里显示本轮状态生成结果及保存进度。原始 JSON 不写入剧情或对话历史。",
                    style = MaterialTheme.typography.bodySmall)
                Text(result.status, color = if (result.accepted) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                Text(listOfNotNull(result.http?.let { "HTTP $it" },
                    "结束原因：${result.finishReason ?: "未取得"}",
                    "公开内容：${result.observedChars} 字符").joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (result.prefixOnly) Text("回复超过状态接收范围；这里只显示已保留的原始开头，复制也仅包含此段。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                when {
                    result.raw == null -> Text("没有取得可展示的公开 content。")
                    result.raw.isEmpty() -> Text("模型返回了空字符串。")
                    result.raw.isBlank() -> Text("模型公开 content 只有空白字符，可复制其原样内容。")
                }
                if (result.raw != null) SelectionContainer {
                    Text(result.raw,
                        modifier = Modifier.heightIn(max = 290.dp).verticalScroll(rememberScrollState())
                            .testTag("creative.state-json-raw"),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = result.raw != null && clipboard != null,
                modifier = Modifier.testTag("creative.state-json-copy"),
                onClick = {
                    result.raw?.let { raw ->
                        val clip = ClipData.newPlainText("本轮状态 JSON", raw)
                        clip.description.extras = PersistableBundle().apply {
                            putBoolean("android.content.extra.IS_SENSITIVE", true)
                        }
                        clipboard?.setPrimaryClip(clip)
                        copied = clipboard != null
                    }
                },
            ) { Text(if (copied) "已复制" else "复制原文") }
        },
        confirmButton = { TextButton(onClick = onClose,
            modifier = Modifier.testTag("creative.state-json-close")) { Text("关闭") } },
    )
}
