package com.example.write

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal enum class HomeTab(val label: String, val icon: Int) {
    WORKS("作品", R.drawable.ic_tab_works),
    CREATE("创作", R.drawable.ic_home_drawer_sparkles),
    PERSONAL("个人", R.drawable.ic_tab_personal),
}

private fun Modifier.liquidTabInk(
    tint: Color,
    head: () -> Float,
    tail: () -> Float,
) = drawWithCache {
    val contour = Path()
    val cell = size.width / HomeTab.entries.size
    val rtl = layoutDirection == LayoutDirection.Rtl
    val cy = size.height / 2f + 16.dp.toPx()
    val half = minOf(5.dp.toPx(), cell * .22f)
    val normalH = 1.55.dp.toPx()
    val reach = minOf(36.dp.toPx(), cell * .6f)
    fun coordinate(index: Float): Float = cell * (if (rtl) HomeTab.entries.size - .5f - index else .5f + index)
    onDrawBehind {
        val front = coordinate(head())
        val back = coordinate(tail())
        val elastic = (front - back).coerceIn(-reach, reach)
        val sign = if (elastic < 0f) -1f else 1f
        val stretch = kotlin.math.abs(elastic)
        val tension = if (reach > 0f) (stretch / (reach * .42f)).coerceIn(0f, 1f) else 0f
        val h = normalH + 1.5.dp.toPx() * tension
        val neck = h * (1f - .59f * tension)
        val rearH = h * (1f - .19f * tension)
        val left = -half - stretch
        val right = half
        val span = right - left
        // One contiguous ink contour: the leading drop pulls first, the waist thins,
        // and its trailing lobe catches up and merges. At rest it is just a short mark.
        fun x(t: Float) = front + sign * (left + span * t)
        contour.reset()
        contour.moveTo(x(0f), cy)
        contour.cubicTo(x(0f), cy - rearH * .75f, x(.10f), cy - rearH, x(.19f), cy - rearH)
        contour.cubicTo(x(.32f), cy - rearH, x(.37f), cy - neck, x(.49f), cy - neck)
        contour.cubicTo(x(.64f), cy - neck, x(.70f), cy - h, x(.81f), cy - h)
        contour.cubicTo(x(.92f), cy - h, x(1f), cy - h * .72f, x(1f), cy)
        contour.cubicTo(x(1f), cy + h * .72f, x(.92f), cy + h, x(.81f), cy + h)
        contour.cubicTo(x(.70f), cy + h, x(.64f), cy + neck, x(.49f), cy + neck)
        contour.cubicTo(x(.37f), cy + neck, x(.32f), cy + rearH, x(.19f), cy + rearH)
        contour.cubicTo(x(.10f), cy + rearH, x(0f), cy + rearH * .75f, x(0f), cy)
        contour.close()
        drawPath(contour, tint)
    }
}

// Icons, focus targets and route state stay in the same stable row. Nothing paints the strip.
@Composable
internal fun HomeTabs(selected: HomeTab, onSelect: (HomeTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val target = selected.ordinal.toFloat()
    // Both animations use the authoritative tab, including drawer/back navigation.
    // A retarget keeps in-flight position and velocity; Compose honors animator duration scale.
    val lead = animateFloatAsState(target, spring(dampingRatio = .95f, stiffness = 300f,
        visibilityThreshold = .0005f), label = "墨滴前缘")
    val trail = animateFloatAsState(target, spring(dampingRatio = 1f, stiffness = 115f,
        visibilityThreshold = .0005f), label = "墨滴后缘")
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(
            Modifier.widthIn(max = 312.dp).fillMaxWidth()
                .liquidTabInk(colors.primary.copy(alpha = .86f), { lead.value }, { trail.value })
                .pointerInput(Unit) {
                    detectDragGestures { change, _ -> change.consume() }
                }
                .selectableGroup().testTag("home.tabs"),
        ) {
            for (tab in HomeTab.entries) {
                val active = tab == selected
                val interactions = remember { MutableInteractionSource() }
                val focused by interactions.collectIsFocusedAsState()
                val ink by animateColorAsState(
                    if (active) colors.primary else colors.onSurfaceVariant,
                    tween(135), label = "栏目墨色",
                )
                Box(
                    Modifier.weight(1f).height(48.dp)
                        .selectable(selected = active, role = Role.Tab, interactionSource = interactions,
                            indication = null, onClick = { onSelect(tab) }),
                    contentAlignment = Alignment.Center,
                ) {
                    if (focused) {
                        Box(Modifier.size(36.dp).border(1.dp, colors.primary, CircleShape))
                    }
                    Icon(painterResource(tab.icon), tab.label, Modifier.size(22.dp), tint = ink)
                }
            }
        }
    }
}


@Composable
internal fun HomeHeading(tab: HomeTab, onOpenMenu: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OpenMenuButton(onOpenMenu)
        Text(tab.label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
    }
}

// 主页只列出已有创作工具，聊天和编辑仍在各自的全屏页面进行。
@Composable
internal fun CreationHome(onOpenMenu: () -> Unit, onOpen: (Page) -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HomeHeading(HomeTab.CREATE, onOpenMenu)
            CreationLink("AI 创作", R.drawable.ic_ai_idea_bulb) { onOpen(Page.STUDIO) }
            CreationLink("多人场景", R.drawable.ic_world) { onOpen(Page.WORLD) }
            CreationLink("小说章节", R.drawable.ic_chapter_contents) { onOpen(Page.NOVEL) }
            CreationLink("角色", R.drawable.ic_setting_role) { onOpen(Page.CREATIVE_CONFIG) }
            CreationLink("世界", R.drawable.ic_setting_world) { onOpen(Page.WORLD_CONFIG) }
            CreationLink("文风", R.drawable.ic_setting_style) { onOpen(Page.STYLE_CONFIG) }
        }
    }
}

@Composable
private fun CreationLink(label: String, icon: Int, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = RoundedCornerShape(18.dp), color = colors.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(shape = RoundedCornerShape(12.dp), color = colors.primaryContainer) {
                DestinationGlyph(icon, null, Modifier.padding(10.dp).size(22.dp), colors.primary)
            }
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Icon(painterResource(R.drawable.ic_home_drawer_chevron), null,
                Modifier.size(18.dp).rotate(-90f), tint = colors.outline)
        }
    }
}
