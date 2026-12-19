package com.example.write

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

private val tabIcons = mapOf(
    Page.CONTACTS to ("角色聊天" to R.drawable.ic_role_contacts),
    Page.STUDIO to ("AI 创作" to R.drawable.ic_ai_idea_bulb),
    Page.WORLD to ("多人场景" to R.drawable.ic_world),
)
internal class CreativeNav(val page: Page, val menu: () -> Unit, val select: (Page) -> Unit, val chapters: (() -> Unit)? = null)
internal val LocalCreativeNav = compositionLocalOf<CreativeNav?> { null }

// Marks controls with their own drag gesture. A quick horizontal sweep on ordinary page content
// is reserved for the drawer, but changing a cursor or operating a sheet must stay local.
internal class DrawerTouchGate { var blockedDown: Long = Long.MIN_VALUE }
internal val LocalDrawerTouchGate = staticCompositionLocalOf { DrawerTouchGate() }

@Composable
internal fun Modifier.keepContentDrag(): Modifier {
    val gate = LocalDrawerTouchGate.current
    return pointerInput(gate) {
        awaitEachGesture { gate.blockedDown = awaitFirstDown(false, PointerEventPass.Initial).uptimeMillis }
    }
}

/** A drag ending inside the same wide icon is not a tap. Leave motion to the drawer;
 * consume only a dragged release before the tab's clickable can turn it into navigation. */
internal fun Modifier.tapOnlyTab() = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(false, PointerEventPass.Initial)
        var moved = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (event.changes.size != 1 || (change.position - down.position).getDistance() > viewConfiguration.touchSlop)
                moved = true
            if (!change.pressed) {
                if (moved) change.consume()
                break
            }
        }
    }
}

@Composable
internal fun CreativeTabs(nav: CreativeNav, enabled: Boolean = true, trailing: @Composable (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().testTag("creative.tabs"), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = nav.menu, enabled = enabled, modifier = Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_home_menu), "打开菜单", Modifier.size(20.dp))
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Row(Modifier.widthIn(max = (72 * creativePages.size).dp).fillMaxWidth().selectableGroup()) {
                creativePages.forEach { page ->
                    val (label, glyph) = tabIcons.getValue(page)
                    val active = page == nav.page
                    Box(Modifier.weight(1f).heightIn(min = 48.dp).tapOnlyTab()
                        .selectable(selected = active, enabled = enabled, role = Role.Tab, onClick = { if (!active) nav.select(page) })
                        .testTag("creative.tab." + page.name)
                        .semantics { contentDescription = "切换到" + label }, contentAlignment = Alignment.Center) {
                        DestinationGlyph(glyph, null, Modifier.size(22.dp),
                            if (active) colors.primary else colors.onSurfaceVariant, selected = active)
                        if (active) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp)
                            .width(16.dp).height(2.dp).background(colors.primary))
                    }
                }
            }
        }
        if (trailing != null) trailing() else Spacer(Modifier.width(48.dp))
    }
}

@Composable
internal fun CompactCopyButton(name: String?, tag: String, enabled: Boolean, choose: () -> Unit) {
    IconButton(onClick = choose, enabled = enabled, modifier = Modifier.size(48.dp).testTag(tag)) {
        Icon(painterResource(R.drawable.ic_creative_copies), name?.let { "选择副本：$it" } ?: "选择副本",
            modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
    }
}
