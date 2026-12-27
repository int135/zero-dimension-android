package com.example.write

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextOverflow

// 创作和多人场景共用一个输入框。标记只代表另一项仍有内容，不改变发送范围。
@Composable
internal fun Modifier.draftMarker(visible: Boolean): Modifier {
    val accent = MaterialTheme.colorScheme.primary
    return if (!visible) this else drawWithContent {
        drawContent()
        drawCircle(accent, 3.dp.toPx(), Offset(size.width - 7.dp.toPx(), 7.dp.toPx()))
    }
}

// Arrow length indicates the current input: upper for speech, lower for scene/action.
internal fun inputSwitchGlyph(sceneMode: Boolean): Int =
    if (sceneMode) R.drawable.ic_input_scene_arrows else R.drawable.ic_input_speech_arrows

internal data class ComposerModeSwitch(val enabled: Boolean, val otherHasText: Boolean, val tag: String, val change: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ComposerModeButton(sceneMode: Boolean, mode: ComposerModeSwitch) {
    val next = if (sceneMode) "切换到我说" else "切换到场景与动作"
    val state = (if (sceneMode) "场景与动作" else "我说") + (if (mode.otherHasText) "，另一项有内容，将一同发送" else "")
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(next) } }, state = rememberTooltipState()) {
        IconButton(onClick = mode.change, enabled = mode.enabled,
            modifier = Modifier.size(48.dp).testTag(mode.tag).draftMarker(mode.otherHasText)
                .semantics { stateDescription = state },
            colors = IconButtonDefaults.iconButtonColors(contentColor = if (sceneMode) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant)) {
            Icon(painterResource(inputSwitchGlyph(sceneMode)), next, Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun ChatInputField(
    value: String,
    sceneMode: Boolean,
    editable: Boolean,
    canSend: Boolean,
    generating: Boolean,
    fieldTag: String,
    actionTag: String,
    onChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    label: String = if (sceneMode) "场景与动作" else "我说",
    modeSwitch: ComposerModeSwitch? = null,
    extraAction: @Composable () -> Unit = {},
) {
    // 切换时保持键盘并移到对应草稿末尾，不带入上一项的输入法选区。
    var field by remember(sceneMode) { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    val current = if (field.text == value) field else TextFieldValue(value, TextRange(value.length))
    OutlinedTextField(
        value = current,
        onValueChange = { next ->
            field = next
            if (next.text != value) onChange(next.text)
        },
        enabled = editable,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        textStyle = writeBodyStyle(),
        // A draft remains readable while generation temporarily locks its input.
        colors = if (LocalWriteDarkTheme.current) {
            val colors = MaterialTheme.colorScheme
            OutlinedTextFieldDefaults.colors(
                focusedTextColor = colors.onSurface, unfocusedTextColor = colors.onSurface,
                disabledTextColor = colors.onSurfaceVariant, disabledLabelColor = colors.onSurfaceVariant,
                disabledBorderColor = colors.outlineVariant,
                focusedLabelColor = colors.primary, unfocusedLabelColor = colors.onSurfaceVariant,
                focusedBorderColor = colors.primary, unfocusedBorderColor = colors.outline,
            )
        } else OutlinedTextFieldDefaults.colors(),
        maxLines = 5,
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier.fillMaxWidth().keepContentDrag().testTag(fieldTag),
        trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                extraAction()
                if (modeSwitch != null) ComposerModeButton(sceneMode, modeSwitch)
                FilledIconButton(
                    onClick = if (generating) onStop else onSend,
                    enabled = generating || (editable && canSend),
                    modifier = Modifier.padding(end = 4.dp).testTag(actionTag),
                ) {
                    if (generating) {
                        Box(Modifier.size(14.dp).background(LocalContentColor.current, RoundedCornerShape(3.dp))
                            .semantics { contentDescription = "停止生成" })
                    } else {
                        Icon(painterResource(R.drawable.ic_ai_send_up), "发送", Modifier.size(22.dp))
                    }
                }
            }
        },
    )
}
