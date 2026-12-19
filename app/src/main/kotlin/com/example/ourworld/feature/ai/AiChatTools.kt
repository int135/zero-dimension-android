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
import androidx.compose.material3.DropdownMenuItem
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
internal fun CreativeMoreMenu(enabled: Boolean, onOneLine: () -> Unit) {
    var expanded by remember(enabled) { mutableStateOf(false) }
    Box {
        AiToolButton(R.drawable.ic_world_more, "更多创作工具", enabled,
            onClick = { expanded = true }, modifier = Modifier.testTag("creative.more"))
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("一句话写作") },
                leadingIcon = { Icon(painterResource(R.drawable.ic_ai_one_line), null) },
                onClick = { expanded = false; onOneLine() },
                modifier = Modifier.testTag("creative.one-line"),
            )
        }
    }
}
