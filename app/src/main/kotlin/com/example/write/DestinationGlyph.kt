package com.example.write

import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource

/** Local illumination inside a native vector glyph; never paints the navigation surface. */
@Composable
internal fun DestinationGlyph(
    icon: Int, description: String?, modifier: Modifier, tint: Color, selected: Boolean = false,
) {
    val lit = if (icon != R.drawable.ic_ai_idea_bulb) modifier else modifier.drawWithCache {
        val center = Offset(size.width * .5f, size.height * .418f)
        val radius = size.minDimension * .45f
        val strength = if (selected) .32f else .13f
        val gradient = Brush.radialGradient(
            0f to tint.copy(alpha = strength),
            .46f to tint.copy(alpha = strength * .57f),
            1f to tint.copy(alpha = 0f),
            center = center, radius = radius,
        )
        onDrawBehind { drawCircle(brush = gradient, radius = radius, center = center) }
    }
    Icon(painterResource(icon), description, lit, tint = tint)
}
