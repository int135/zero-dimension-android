package com.example.write

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

// 侧栏使用实底渐变和细边线，正文不会透到菜单文字下方。
@Composable
internal fun Modifier.navigationGlass(shape: Shape): Modifier {
    val colors = MaterialTheme.colorScheme
    val surface = Brush.verticalGradient(listOf(
        lerp(colors.surface, colors.primary, .075f),
        colors.surface,
        lerp(colors.surface, colors.primary, .10f),
    ))
    val rim = Brush.linearGradient(listOf(
        colors.primary.copy(alpha = .30f),
        colors.onSurface.copy(alpha = .08f),
        colors.primary.copy(alpha = .20f),
    ))
    return shadow(3.dp, shape, clip = false, ambientColor = colors.primary, spotColor = colors.scrim)
        .clip(shape).background(surface).border(1.dp, rim, shape)
}
