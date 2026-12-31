package com.example.write

import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.example.ourworld.feature.ai.AiToolButton

// 两个输入栏共用同一个 48dp 入口。清空前展示作用范围，取消不会改变记忆。
@Composable
internal fun RoleMemoryTool(
    active: Boolean?, enabled: Boolean, tag: String, scope: String,
    onInspect: () -> Unit, dormant: Boolean = false, inspectOnly: Boolean = false, onChange: (Boolean) -> Unit,
) {
    var confirming by remember(active, scope) { mutableStateOf(false) }
    val on = active == true
    // 大脑右下角的勾、叉区分开关，夜间也不依赖颜色判断。
    val icon = if (on) R.drawable.ic_role_memory_on else R.drawable.ic_role_memory_off
    val tint = if (on) MaterialTheme.colorScheme.primary else LocalContentColor.current
    val label = if (inspectOnly) "查看本轮已写入的角色状态" else if (on) "角色记忆已开启，查看或关闭" else "开启角色记忆"
    CompositionLocalProvider(LocalContentColor provides tint) {
        AiToolButton(icon, label, enabled && active != null, onClick = {
            if (inspectOnly) onInspect() else if (on || dormant) confirming = true else onChange(true)
        }, modifier = Modifier.size(48.dp).testTag(tag).semantics {
            selected = on
            stateDescription = if (on) "已开启" else "已关闭"
        })
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text(if (on) "角色记忆已开启" else "重新开始记录？") },
        text = {
            val action = if (on) "每轮先根据角色设定和已有剧情生成状态，再生成正文。没有参考内容时会自动初始化。关闭会清空" else "检测到旧版记忆。开启前将清空"
            Text("${action}${scope}的角色动态记忆，无法撤销。角色设定、对话和剧情概要会保留。重新开启后从新一轮记录角色状态。是否引用已有概要由「剧情概要」开关决定。")
        },
        dismissButton = {
            androidx.compose.foundation.layout.Row {
                TextButton(onClick = { confirming = false; onInspect() }) { Text("查看状态") }
                TextButton(onClick = { confirming = false }) { Text("取消") }
            }
        },
        confirmButton = {
            TextButton(enabled = enabled, onClick = { confirming = false; onChange(!on) }) {
                Text(if (on) "关闭并清空" else "清空并开启", color = MaterialTheme.colorScheme.error)
            }
        },
    )
}
