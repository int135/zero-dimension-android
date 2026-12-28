package com.example.ourworld.feature.ai

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

@Composable
internal fun PlotSummaryUsage(text:String, limit:Int, tag:String) {
    val used=plotSummaryUsed(text)
    val near=plotSummaryNearLimit(used,limit)
    Text(
        "估算 Token：$used / $limit"+
            when { used>limit -> " · 已超过阈值";near -> " · 接近上限";else -> "" },
        modifier=Modifier.testTag(tag),
        style=MaterialTheme.typography.labelMedium,
        color=if(near) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    )
}


@Composable
internal fun PlotThresholdDialog(notices:PlotThresholdNotices) {
    val items by notices.pending.collectAsState()
    val notice=items.firstOrNull() ?: return
    val scope=if(notice.scene) "场景" else "章节"
    AlertDialog(
        onDismissRequest={notices.acknowledge(notice)},
        title={Text("概要容量提醒")},
        text={Text(notice.source+"\n注意：当前"+scope+"概要已超过"+CHAPTER_TOKENS+"估算Token，本次概要已完整保存。"+
            "继续创作可能增加后续上下文负担。\n估算 Token："+notice.used+" / "+CHAPTER_TOKENS,
            modifier=Modifier.testTag("creative.plot.threshold.notice"))},
        confirmButton={TextButton(onClick={notices.acknowledge(notice)}){Text("知道了")}}
    )
}
