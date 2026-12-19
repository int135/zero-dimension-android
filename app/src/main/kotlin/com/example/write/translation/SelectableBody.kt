package com.example.write.translation

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import com.example.write.writeBodyStyle
import com.example.write.keepContentDrag

// The offsets belong to ONE immutable message. Reject stale/collapsed or broken UTF-16
// ranges; never expand a failed selection to a whole message or a conversation.
internal fun selectedExcerpt(text: String, anchor: Int, focus: Int): String? {
    if (anchor !in 0..text.length || focus !in 0..text.length || anchor == focus) return null
    val start = minOf(anchor, focus)
    val end = maxOf(anchor, focus)
    fun splitsPair(at: Int) = at > 0 && at < text.length &&
        text[at - 1].isHighSurrogate() && text[at].isLowSurrogate()
    return if (splitsPair(start) || splitsPair(end)) null else text.substring(start, end)
}

internal data class TurnCommand(val label: String, val run: () -> Unit)

/** Native selection handles, copy and explicit select-all stay inside this one body.
 * The excerpt is read again at click time: a user may drag either handle after opening the toolbar. */
@Composable
internal fun SelectableBody(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = writeBodyStyle(),
    translate: Boolean = true,
    excerptLabel: String? = null,
    onExcerpt: ((String) -> Unit)? = null,
    turnCommands: List<TurnCommand> = emptyList(),
    onShortTap: (() -> Unit)? = null,
) = key(text) {
    val field = remember { TextFieldState(initialText = text) }
    var translation by remember { mutableStateOf<String?>(null) }
    val currentTap by rememberUpdatedState(onShortTap)
    val currentExcerpt by rememberUpdatedState(onExcerpt)
    val currentCommands by rememberUpdatedState(turnCommands)
    val textStyle = if (style.color == Color.Unspecified) style.copy(color = LocalContentColor.current) else style
    fun excerpt(): String? = selectedExcerpt(text, field.selection.start, field.selection.end)

    // Observe a plain reader tap without consuming it. Long presses, drags and the tap
    // that dismisses an existing selection belong to the field, not the reader chrome.
    val readerTap = if (onShortTap == null) Modifier else Modifier.pointerInput(field) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var eligible = field.selection.collapsed
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val one = event.changes.singleOrNull()
                if (one == null || one.id != down.id ||
                    one.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis ||
                    (one.position - down.position).getDistance() > viewConfiguration.touchSlop) eligible = false
                if (eligible && one != null && !one.pressed) currentTap?.invoke()
            } while (event.changes.any { it.pressed })
        }
    }
    Box(modifier.then(if (field.selection.collapsed) Modifier else Modifier.keepContentDrag()).then(readerTap).appendTextContextMenuComponents {
        if (!excerpt().isNullOrBlank()) {
            if (translate) item("write.translate.excerpt", "翻译片段") {
                val selected = excerpt()
                close()
                if (!selected.isNullOrBlank()) translation = selected
            }
            if (excerptLabel != null && currentExcerpt != null) item("write.apply.excerpt", excerptLabel) {
                val selected = excerpt()
                close()
                if (!selected.isNullOrBlank()) currentExcerpt?.invoke(selected)
            }
        }
        if (currentCommands.isNotEmpty()) {
            separator()
            currentCommands.forEach { command ->
                item("write.turn." + command.label, command.label) {
                    close()
                    currentCommands.firstOrNull { it.label == command.label }?.run?.invoke()
                }
            }
        }
    }) {
        BasicTextField(state = field, readOnly = true, textStyle = textStyle)
    }
    translation?.let { original -> ContextTranslationDialog(original) { translation = null } }
}
