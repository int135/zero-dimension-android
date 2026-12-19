package com.example.write

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Mount once over the existing chat; replace only the content when moving between form steps. */
@Composable
internal fun BoxScope.AdaptiveConversationOverlay(
    title: String,
    dismissEnabled: Boolean,
    onDismiss: () -> Unit,
    panelTag: String,
    content: @Composable () -> Unit,
) {
    val dismiss by rememberUpdatedState(onDismiss)
    val canDismiss by rememberUpdatedState(dismissEnabled)
    Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.13f))
        .pointerInput(Unit) { detectTapGestures { if (canDismiss) dismiss() } })
    BoxWithConstraints(Modifier.matchParentSize()) {
        val wide = maxWidth >= 640.dp
        val height = if (wide) maxHeight - 24.dp else maxHeight * 0.80f
        Surface(
            modifier = Modifier.align(if (wide) Alignment.CenterEnd else Alignment.BottomCenter)
                .padding(if (wide) 12.dp else 8.dp).widthIn(max = if (wide) 420.dp else 540.dp).fillMaxWidth()
                .heightIn(max = height.coerceAtLeast(0.dp)).testTag(panelTag)
                .semantics { paneTitle = title }.pointerInput(Unit) { detectTapGestures { } },
            shape = RoundedCornerShape(20.dp), tonalElevation = 6.dp, shadowElevation = 8.dp, content = content,
        )
    }
}
