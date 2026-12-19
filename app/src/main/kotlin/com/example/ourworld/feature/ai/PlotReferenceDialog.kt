package com.example.ourworld.feature.ai

import android.database.sqlite.SQLiteDatabase
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal data class PlotReference(val label:String="",val full:String="",val early:String="",val recorded:Boolean=true)
internal fun SQLiteDatabase.readUsedPlot(copy:String,thread:String):PlotReference? =
    queryList("""SELECT p.input_id,p.source_label,p.full_text,p.early_text FROM threads t JOIN messages a ON a.thread_id=t.id
        LEFT JOIN creative_state_turns s ON s.reply_id=a.id LEFT JOIN plot_reference p ON p.input_id=s.input_id
        WHERE t.copy_id=? AND t.id=? AND a.role='assistant' ORDER BY a.id DESC LIMIT 1""",arrayOf(copy,thread)){
            if(isNull(0)) PlotReference(recorded=false) else PlotReference(getString(1),getString(2),getString(3))
        }.firstOrNull()

@Composable
internal fun PlotReferenceDialog(value:PlotReference?,loading:Boolean=false,failed:Boolean=false,close:()->Unit) {
    AlertDialog(onDismissRequest=close,title={Text("参考概要")},text={
        Column(Modifier.fillMaxWidth().heightIn(max=385.dp).verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(8.dp)) {
            when {
                loading -> Text("正在读取…")
                failed -> Text("暂时无法读取这轮的记录。")
                value==null -> Text("这个会话还没有回复。")
                !value.recorded -> Text("这一轮没有保存参考快照，无法核对当时的概要。")
                value.full.isEmpty() && value.early.isEmpty() -> Text("上一轮没有引用概要。")
                else -> {
                    Text("上一轮实际随请求发送的内容",style=MaterialTheme.typography.labelMedium)
                    if(value.full.isNotEmpty()) {
                        Text(value.label,style=MaterialTheme.typography.titleSmall)
                        SelectionContainer {Text(value.full)}
                    }
                    if(value.early.isNotEmpty()) {
                        Text("本会话早期摘要",style=MaterialTheme.typography.titleSmall)
                        SelectionContainer {Text(value.early)}
                    }
                }
            }
        }
    },confirmButton={TextButton(onClick=close){Text("关闭")}})
}
