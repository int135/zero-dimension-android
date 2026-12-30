package com.example.ourworld.feature.ai

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import com.example.write.R
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AiToolButton(icon: Int, label: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = onClick, enabled = enabled, modifier = modifier) {
            Icon(painterResource(icon), contentDescription = label)
        }
    }
}

// 低频创作工具统一放在省略号下，菜单锚点跟随输入栏和软键盘移动。
@Composable
internal fun CreativeMoreMenu(
    enabled: Boolean,
    canContinue: Boolean,
    onOneLine: () -> Unit,
    onContinue: () -> Unit,
    onCustomize: () -> Unit,
    onRoles: () -> Unit,
    onStory: () -> Unit,
    onStateJson: (() -> Unit)? = null,
    canStartOneLine: Boolean = true,
) {
    var expanded by remember(enabled) { mutableStateOf(false) }
    fun select(action: () -> Unit) {
        expanded = false
        action()
    }
    Box {
        AiToolButton(R.drawable.ic_world_more, "更多创作工具", enabled,
            onClick = { expanded = true }, modifier = Modifier.testTag("creative.more"))
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            CreativeMenuItem("一句话写作", R.drawable.ic_ai_one_line, "creative.one-line", enabled = canStartOneLine) { select(onOneLine) }
            CreativeMenuItem("快捷续写", R.drawable.ic_ai_continue, "creative.continue",
                enabled = canContinue, onLongClick = { select(onCustomize) }) { select(onContinue) }
            CreativeMenuItem("角色设定", R.drawable.ic_setting_role, "creative.roles") { select(onRoles) }
            CreativeMenuItem("剧情概要", R.drawable.ic_plot_summary, "creative.story") { select(onStory) }
            onStateJson?.let { action ->
                CreativeMenuItem("查看本轮状态 JSON", R.drawable.ic_state_json, "creative.state-json") { select(action) }
            }
        }
    }
}

// 整行响应轻点和长按，保留原先的长按设字数操作，避免菜单和内部图标抢点击。
@Composable
internal fun CreativeMenuItem(
    label: String, icon: Int, tag: String, enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val color = MaterialTheme.colorScheme.onSurface
    val tint = if (enabled) color else color.copy(alpha = 0.38f)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
            .combinedClickable(
                enabled = enabled, role = Role.Button, onClick = onClick, onLongClick = onLongClick,
                onLongClickLabel = if (onLongClick == null) null else "设置本次续写字数",
            ).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(24.dp), tint = tint)
        Text(label, Modifier.padding(start = 12.dp), color = tint, style = MaterialTheme.typography.bodyLarge)
    }
}
