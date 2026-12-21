package com.example.write

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerValue
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.launch

internal val LocalWriteDrawerIsOpen = compositionLocalOf { false }

@Composable
internal fun WriteDrawer(
    librarySelected: Boolean,
    studioSelected: Boolean,
    worldSelected: Boolean,
    contactsSelected: Boolean,
    creativeConfigSelected: Boolean,
    onLibrary: () -> Unit,
    onStudio: () -> Unit,
    onWorld: () -> Unit,
    onContacts: () -> Unit,
    onCreativeConfig: (Page) -> Unit,
    onSettings: () -> Unit,
    configPage: Page = Page.CREATIVE_CONFIG,
    darkTheme: Boolean = false,
    onToggleTheme: (Offset?) -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (onOpenMenu: () -> Unit) -> Unit,
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val touchGate = remember { DrawerTouchGate() }
    val scope = rememberCoroutineScope()
    val open: () -> Unit = { scope.launch { drawer.open() } }
    val toggle: () -> Unit = {
        scope.launch {
            if (drawer.targetValue == DrawerValue.Open || drawer.isOpen) drawer.close() else drawer.open()
        }
    }
    fun close(action: (() -> Unit)? = null) {
        scope.launch { drawer.close(); action?.invoke() }
    }
    val colors = MaterialTheme.colorScheme
    val drawerVisible = drawer.isOpen || drawer.targetValue == DrawerValue.Open
    // 只虚化菜单以外的背景，侧栏本身保持实底和清晰文字。
    val canBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val blurRadius by animateDpAsState(if (drawerVisible && canBlur) 10.dp else 0.dp,
        tween(200), label = "侧栏背景虚化")
    var themeOrigin by remember { mutableStateOf<Offset?>(null) }
    // 收起手势覆盖侧栏和遮罩，打开手势只在正文区域监听，底栏保留点按。
    BoxWithConstraints(Modifier.fillMaxSize().onMenuSwipe(drawer.isOpen && !drawer.isAnimationRunning, opened = true, gate = touchGate) {
        close()
    }) {
        // Leave a tappable scrim on unusually narrow windows without growing on tablets.
        val drawerWidth = minOf(256.dp, maxWidth * .84f)
        ModalNavigationDrawer(
            drawerState = drawer,
            scrimColor = colors.scrim.copy(alpha = .20f),
            gesturesEnabled = drawer.isOpen,
            drawerContent = {
                ModalDrawerSheet(
                    drawerState = drawer,
                    modifier = Modifier.width(drawerWidth).testTag("write-drawer").semantics {
                        if (drawerVisible) customActions = listOf(CustomAccessibilityAction("收起侧栏") { close(); true })
                    },
                    drawerShape = RectangleShape,
                    drawerContainerColor = colors.surface,
                    drawerContentColor = colors.onSurface,
                    drawerTonalElevation = 0.dp,
                    windowInsets = WindowInsets(0, 0, 0, 0),
                ) {
                    Column(
                        Modifier.fillMaxHeight().fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        DrawerBrand()
                        Column(
                            modifier = Modifier.fillMaxWidth().weight(1f)
                                .verticalScroll(rememberScrollState()).padding(top = 12.dp, bottom = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            WritingSection("作品", librarySelected) {
                                WritingBranch("书架", R.drawable.ic_home_library, librarySelected, last = false) { close(onLibrary) }
                                WritingBranch("游戏", R.drawable.ic_drawer_gamepad, active = false, last = true, onClick = null)
                            }
                            WritingSection("创作", contactsSelected || studioSelected || worldSelected) {
                                WritingBranch("AI 创作", R.drawable.ic_ai_idea_bulb, studioSelected, last = false) { close(onStudio) }
                                WritingBranch("多人场景", R.drawable.ic_world, worldSelected, last = false) { close(onWorld) }
                                WritingBranch("角色聊天", R.drawable.ic_role_contacts, contactsSelected, last = true) { close(onContacts) }
                            }
                            WritingSection("设定", creativeConfigSelected) {
                                WritingBranch("角色", R.drawable.ic_setting_role, creativeConfigSelected && configPage == Page.CREATIVE_CONFIG, last = false) {
                                    close { onCreativeConfig(Page.CREATIVE_CONFIG) }
                                }
                                WritingBranch("世界", R.drawable.ic_setting_world, creativeConfigSelected && configPage == Page.WORLD_CONFIG, last = false) {
                                    close { onCreativeConfig(Page.WORLD_CONFIG) }
                                }
                                WritingBranch("文风", R.drawable.ic_setting_style, creativeConfigSelected && configPage == Page.STYLE_CONFIG, last = true) {
                                    close { onCreativeConfig(Page.STYLE_CONFIG) }
                                }
                            }
                        }
                        HorizontalDivider(
                            modifier = Modifier.fillMaxWidth().testTag("write-drawer-footer-rule"),
                            thickness = 1.dp, color = colors.outlineVariant.copy(alpha = .56f),
                        )
                        Row(Modifier.fillMaxWidth().testTag("write-drawer-tools"),
                            horizontalArrangement = Arrangement.Start, verticalAlignment = Alignment.CenterVertically) {
                            // 两个工具使用相邻的完整触区，避免按钮内缩后中间留下空隙。
                            IconButton(
                                onClick = { onToggleTheme(themeOrigin) },
                                modifier = Modifier.size(48.dp).onGloballyPositioned { themeOrigin = it.boundsInWindow().center },
                            ) {
                                Icon(
                                    painterResource(if (darkTheme) R.drawable.ic_home_drawer_sun else R.drawable.ic_home_drawer_moon),
                                    if (darkTheme) "切换到日间主题" else "切换到夜间主题",
                                    modifier = Modifier.size(20.dp),
                                    tint = colors.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { close(onSettings) }, modifier = Modifier.size(48.dp)) {
                                Icon(painterResource(R.drawable.ic_home_drawer_settings), "设置",
                                    modifier = Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            },
        ) {
            val canOpen = !drawerVisible && !drawer.isAnimationRunning
            // 给全局导航留出一行，避免遮住聊天输入框、章节末尾和阅读工具。
            Column(Modifier.fillMaxSize().blur(blurRadius)) {
                Box(Modifier.fillMaxWidth().weight(1f).testTag("app-menu-swipe")
                    .onMenuSwipe(canOpen, opened = false, gate = touchGate, onSwipe = open).semantics {
                    if (canOpen) customActions = listOf(CustomAccessibilityAction("打开菜单") { open(); true })
                }) {
                    CompositionLocalProvider(LocalWriteDrawerIsOpen provides drawerVisible, LocalDrawerTouchGate provides touchGate) { content(toggle) }
                }
                bottomBar()
            }
        }
    }
    // Close the drawer before navigating back or leaving an active editor.
    BackHandler(enabled = drawerVisible) { close() }
}

@Composable
internal fun OpenMenuButton(onOpen: () -> Unit) {
    IconButton(onClick = onOpen) {
        Icon(painterResource(R.drawable.ic_home_menu), contentDescription = "打开菜单")
    }
}

@Composable
private fun DrawerBrand() {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().testTag("write-drawer-brand")
            .padding(start = 4.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        // One unchanged launcher silhouette; the drawer supplies its own theme-aware paper and ink.
        val paper = colors.primaryContainer
        val accentLight = colors.primary.luminance()
        val paperLight = paper.luminance()
        val contrast = (maxOf(accentLight, paperLight) + .05f) / (minOf(accentLight, paperLight) + .05f)
        val ink = if (contrast >= 4.5f) colors.primary else colors.onPrimaryContainer
        Box(Modifier.size(39.dp).testTag("write-drawer-brand-logo").background(paper, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center) {
            // The central 72/108 of the shared vector fills the paper, as on the launcher.
            // Keep this 39dp parent unclipped: the last ~5dp of ink may enter the 9dp title gap.
            Image(painterResource(R.drawable.ic_ink), contentDescription = null, modifier = Modifier.requiredSize(58.5.dp),
                colorFilter = ColorFilter.tint(ink))
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold, color = colors.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            // CJK fallback fonts may lack italic glyphs. Shear once; no synthetic font italic.
            Text(stringResource(R.string.drawer_brand_detail), style = MaterialTheme.typography.labelSmall.copy(
                fontStyle = FontStyle.Normal, textGeometricTransform = TextGeometricTransform(skewX = -.18f)),
                color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun WritingSection(label: String, active: Boolean, content: @Composable () -> Unit) {
    var expanded by rememberSaveable(label) { mutableStateOf(true) }
    val angle by animateFloatAsState(if (expanded) 0f else -90f, tween(180), label = "菜单箭头")
    val colors = MaterialTheme.colorScheme
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics {
                    heading()
                    stateDescription = if (expanded) "已展开" else "已折叠"
                }.padding(horizontal = 5.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.width(3.dp).height(16.dp)
                .background(if (active) colors.primary else colors.outlineVariant, CircleShape))
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold, color = if (active) colors.primary else colors.onSurface)
            Icon(painterResource(R.drawable.ic_home_drawer_chevron), contentDescription = null,
                modifier = Modifier.size(16.dp).rotate(angle), tint = colors.onSurfaceVariant)
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(200), expandFrom = Alignment.Top) + fadeIn(tween(170)),
            exit = shrinkVertically(tween(170), shrinkTowards = Alignment.Top) + fadeOut(tween(130)),
        ) { Column(Modifier.padding(start = 9.dp)) { content() } }
    }
}

@Composable
private fun WritingBranch(label: String, icon: Int, active: Boolean, last: Boolean, onClick: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val branchColor = colors.onSurfaceVariant.copy(alpha = .37f)
    Box(Modifier.fillMaxWidth()) {
        Canvas(Modifier.matchParentSize()) {
            val x = 3.dp.toPx()
            val centerY = size.height / 2f
            val radius = 7.dp.toPx()
            val stem = Path().apply {
                moveTo(x, 0f)
                lineTo(x, centerY - radius)
                quadraticTo(x, centerY, x + radius, centerY)
                lineTo(22.dp.toPx(), centerY)
            }
            if (!last) drawLine(
                branchColor, Offset(x, centerY - radius), Offset(x, size.height), strokeWidth = 1.dp.toPx(),
            )
            drawPath(stem, color = if (active) colors.primary else branchColor,
                style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round))
        }
        DrawerItem(label, icon, Modifier.padding(start = 25.dp), active, onClick)
    }
}

@Composable
private fun DrawerItem(label: String, icon: Int, modifier: Modifier, active: Boolean, onClick: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val contentColor = when {
        onClick == null -> colors.onSurfaceVariant.copy(alpha = .68f)
        active -> colors.primary
        else -> colors.onSurface
    }
    val selectedTint = colors.primary.copy(alpha = .09f)
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)
            .drawBehind {
                // Keep the full hit target; the square-edged selection is visually slimmer.
                if (active) {
                    val inset = 4.dp.toPx()
                    drawRect(selectedTint, Offset(0f, inset), Size(size.width, size.height - inset * 2))
                }
            }
            .clickable(enabled = onClick != null, role = Role.Button) { onClick?.invoke() }
            .semantics {
                selected = active
                if (onClick == null) stateDescription = "未开放"
            }
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        DestinationGlyph(icon, description = null,
            tint = if (active || onClick == null) contentColor else colors.onSurfaceVariant,
            modifier = Modifier.size(18.dp), selected = active)
        Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, color = contentColor)
    }
}

@Composable
private fun Modifier.onMenuSwipe(enabled: Boolean, opened: Boolean, gate: DrawerTouchGate, onSwipe: () -> Unit): Modifier {
    val action = rememberUpdatedState(onSwipe)
    val direction = LocalLayoutDirection.current
    val density = LocalDensity.current
    val systemGestures = WindowInsets.systemGestures
    val ltr = direction == LayoutDirection.Ltr
    val systemEdge = if (ltr) systemGestures.getLeft(density, direction) else systemGestures.getRight(density, direction)
    val halfHeight = with(density) { 100.dp.toPx() }
    // 手势导航下为屏幕中段保留贴边入口，其他位置仍能用系统返回。
    val edgeModifier = if (!enabled || opened || systemEdge == 0) this else systemGestureExclusion { layout ->
        val mid = layout.size.height / 2f
        val reserved = minOf(systemEdge.toFloat(), layout.size.width.toFloat())
        val x = if (ltr) 0f else layout.size.width - reserved
        Rect(x, maxOf(0f, mid - halfHeight), x + reserved, minOf(mid + halfHeight, mid * 2f))
    }
    return edgeModifier.pointerInput(enabled, opened, ltr, gate) {
        if (!enabled) return@pointerInput
        val sign = if (ltr != opened) 1 else -1
        val touchSlop = viewConfiguration.touchSlop
        val distance = if (opened) 32.dp.toPx() else maxOf(16.dp.toPx(), touchSlop)
        awaitEachGesture {
            // Opening observes children first, so horizontal scrolling/selection can keep its gesture.
            // Closing the visible drawer retains its gesture over menu rows and the scrim.
            val pass = if (opened) PointerEventPass.Initial else PointerEventPass.Main
            val down = awaitFirstDown(requireUnconsumed = false, pass = pass)
            if (!opened && gate.blockedDown == down.uptimeMillis) return@awaitEachGesture

            var tracking = false
            while (true) {
                val event = awaitPointerEvent(pass)
                val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) return@awaitEachGesture

                if (!opened && !tracking && change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis)
                    return@awaitEachGesture
                val delta = change.position - down.position
                val horizontal = delta.x * sign
                val vertical = abs(delta.y)
                if (!tracking) {
                    if (abs(delta.x) < touchSlop && vertical < touchSlop) {
                        if (!change.pressed) return@awaitEachGesture
                        continue
                    }
                    if (horizontal <= vertical * 1.5f) return@awaitEachGesture
                    tracking = true
                }
                // 避免手指滑过菜单项或遮罩时同时触发点击。
                change.consume()
                // 短滑达到距离就开始展开，不必继续拖到松手。收起仍按原有松手位置判断。
                if ((!opened || !change.pressed) && horizontal >= distance && horizontal > vertical * 1.5f) {
                    action.value()
                    return@awaitEachGesture
                }
                if (!change.pressed) return@awaitEachGesture
            }
        }
    }
}
