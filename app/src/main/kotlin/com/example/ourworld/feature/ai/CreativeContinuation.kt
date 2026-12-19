package com.example.ourworld.feature.ai

import com.example.write.R
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

internal const val DEFAULT_CONTINUATION_WORDS = 1000

internal fun continuationPrompt(words: Int) =
    "请从当前剧情的最后一个承接点接着写，续写约 ${words} 个中文字。直接写正文，延续现有设定、人物状态和叙事风格，推进接下来的情节。"

@Composable
internal fun CreativeContinuationButton(enabled: Boolean, onContinue: () -> Unit, onCustomize: () -> Unit) {
    // 轻点使用默认字数，长按可设置本次续写的篇幅。
    Box(
        Modifier.size(48.dp).clip(CircleShape).combinedClickable(
            enabled = enabled,
            role = Role.Button,
            onClickLabel = "续写约 $DEFAULT_CONTINUATION_WORDS 字",
            onLongClickLabel = "设置本次续写字数",
            onLongClick = onCustomize,
            onClick = onContinue,
        ),
        contentAlignment = Alignment.Center,
    ) {
        val color = LocalContentColor.current
        Icon(painterResource(R.drawable.ic_ai_continue), contentDescription = "快捷续写",
            tint = if (enabled) color else color.copy(alpha = 0.38f))
    }
}

@Composable
internal fun CreativeContinuationDialog(onClose: () -> Unit, onContinue: (Int) -> Unit) {
    var words by remember { mutableStateOf(DEFAULT_CONTINUATION_WORDS.toString()) }
    val length = words.toIntOrNull()?.takeIf { it in 1..CREATIVE_REPLY_LIMIT }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("快捷续写") },
        text = {
            OutlinedTextField(
                value = words,
                onValueChange = { value -> words = value.filter(Char::isDigit).take(CREATIVE_REPLY_LIMIT.toString().length) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("本次续写字数") },
                suffix = { Text("字") },
                singleLine = true,
                isError = words.isNotEmpty() && length == null,
                supportingText = if (length == null && words.isNotEmpty()) {
                    { Text("请输入 1 至 $CREATIVE_REPLY_LIMIT 字") }
                } else null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
        confirmButton = {
            TextButton(enabled = length != null, onClick = { length?.let(onContinue) }) { Text("开始续写") }
        },
    )
}
