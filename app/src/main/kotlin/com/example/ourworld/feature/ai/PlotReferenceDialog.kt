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
import org.json.JSONObject

internal data class PlotReference(val label:String="",val full:String="",val early:String="",val recorded:Boolean=true,
    val session:String="") {
    val empty get() = full.isBlank() && session.isBlank() && early.isBlank()

    fun sections() = buildString {
        if (full.isNotBlank()) appendLine("【$label】").appendLine(full)
        if (session.isNotBlank()) appendLine("【当前会话概要】").appendLine(session)
        if (early.isNotBlank()) appendLine("【本会话早期摘要】").appendLine(early)
    }.trimEnd()

    fun json() = JSONObject().apply {
        if (full.isNotBlank()) put("full", full)
        if (session.isNotBlank()) put("session", session)
        if (early.isNotBlank()) put("early", early)
    }

    fun attachTo(payload: JSONObject) {
        if (!empty) payload.put("overviews", json())
    }
}

internal fun StoryMemoryUse?.reference(session: String, early: String) = PlotReference(
    label = when {
        this == null -> ""
        through.id.startsWith("shared:") -> "同副本全文概要"
        else -> "截至「${through.title}」的前文概要"
    }, full = this?.text.orEmpty(), early = early, session = session)

internal data class TurnOverviews(val story: StoryMemoryUse? = null, val session: String = "", val early: String = "",
    val pendingFull: Boolean = false, val pendingSession: Boolean = false, val skipReason: String = "") {
    val reference = story.reference(session, early)
    val pending get() = pendingFull || pendingSession
    val needsFirst get() = (pendingFull && reference.full.isBlank()) || (pendingSession && session.isBlank())
    companion object {
        val disabled = TurnOverviews(skipReason = "发送时「剧情概要」已关闭。开启后，后续创作可引用已有概要。")
    }
}

internal fun createSessionReferences(db: SQLiteDatabase) {
    db.execSQL("""CREATE TABLE plot_session_reference(
        input_id INTEGER PRIMARY KEY REFERENCES plot_reference(input_id) ON DELETE CASCADE,
        body TEXT NOT NULL)""")
}

// Empty snapshots have no source title. Keep the send-time explanation there, out of model input.
private const val SKIPPED = "skipped:"

internal fun SQLiteDatabase.saveUsedPlot(input: Long, reference: PlotReference, skipReason: String = "") {
    val label = if (reference.empty && skipReason.isNotBlank()) SKIPPED + skipReason else reference.label
    insertOrThrow("plot_reference", null, values("input_id" to input, "source_label" to label,
        "full_text" to reference.full, "early_text" to reference.early))
    if (reference.session.isNotBlank()) insertOrThrow("plot_session_reference", null,
        values("input_id" to input, "body" to reference.session))
}

internal fun SQLiteDatabase.readUsedPlot(copy:String,thread:String):PlotReference? =
    queryList("""SELECT p.input_id,p.source_label,p.full_text,p.early_text,c.body FROM threads t JOIN messages a ON a.thread_id=t.id
        LEFT JOIN creative_state_turns s ON s.reply_id=a.id LEFT JOIN plot_reference p ON p.input_id=s.input_id
        LEFT JOIN plot_session_reference c ON c.input_id=p.input_id
        WHERE t.copy_id=? AND t.id=? AND a.role='assistant' ORDER BY a.id DESC LIMIT 1""",arrayOf(copy,thread)){
            if(isNull(0)) PlotReference(recorded=false) else PlotReference(getString(1),getString(2),getString(3),session=getString(4).orEmpty())
        }.firstOrNull()

@Composable
internal fun PlotReferenceDialog(value:PlotReference?,loading:Boolean=false,failed:Boolean=false,
    onOverview: (() -> Unit)? = null, close:()->Unit) {
    AlertDialog(onDismissRequest=close,title={Text("参考概要")},text={
        Column(Modifier.fillMaxWidth().heightIn(max=385.dp).verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(8.dp)) {
            when {
                loading -> Text("正在读取…")
                failed -> Text("暂时无法读取这轮的记录。")
                value==null -> Text("这个会话还没有回复。")
                !value.recorded -> Text("这一轮没有保存参考快照，无法核对当时的概要。")
                value.empty -> {
                    Text("上一轮没有引用概要。")
                    Text(if (value.label.startsWith(SKIPPED)) value.label.removePrefix(SKIPPED)
                        else "这里记录发送时实际引用的内容，之后整理的概要不会补入这一轮。")
                }
                else -> {
                    Text("上一轮实际随请求发送的内容",style=MaterialTheme.typography.labelMedium)
                    if(value.full.isNotEmpty()) {
                        Text(value.label,style=MaterialTheme.typography.titleSmall)
                        SelectionContainer {Text(value.full)}
                    }
                    if(value.session.isNotEmpty()) {
                        Text("当前会话概要",style=MaterialTheme.typography.titleSmall)
                        SelectionContainer {Text(value.session)}
                    }
                    if(value.early.isNotEmpty()) {
                        Text("本会话早期摘要",style=MaterialTheme.typography.titleSmall)
                        SelectionContainer {Text(value.early)}
                    }
                }
            }
        }
    },confirmButton={TextButton(onClick=close){Text("关闭")}}, dismissButton = {
        if (onOverview != null && !loading && !failed && value?.empty != false) {
            TextButton(onClick = { close(); onOverview() }) { Text("查看剧情概要") }
        }
    })
}
