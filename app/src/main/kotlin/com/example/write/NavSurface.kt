package com.example.write

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag

/** Draw once across the real window, not once behind the editor and again behind navigation. */
@Composable
internal fun WritePageSurface(creative: Boolean, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier = Modifier.fillMaxSize(), color = colors.surface) {
        val sheet = if (creative)
            Modifier.background(Brush.verticalGradient(listOf(colors.surface, colors.background)))
        else Modifier
        Box(Modifier.fillMaxSize().then(sheet).testTag("write.window-surface")) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) { content() }
        }
    }
}

