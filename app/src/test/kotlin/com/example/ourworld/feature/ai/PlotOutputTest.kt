package com.example.ourworld.feature.ai

import org.junit.Assert.*
import org.junit.Test

class PlotOutputTest {
    @Test fun explicitlyLabeledPlainTextAndLegacyJsonKeepCompleteDistinctBodies(){
        val pair=PlotPair("港口收到了回信。","一封回信把港口与灯塔连在一起。")
        assertEquals(pair,parsePlotPair("【本段概要】\n港口收到了回信。\n【全文概要】\n一封回信把港口与灯塔连在一起。"))
        assertEquals(pair,parsePlotPair("${FM}json\n"+org.json.JSONObject().put("local",pair.local).put("full",pair.full)+"\n$FM"))
    }
    @Test fun halfBlankDuplicateOverlongOrUnlabeledSummariesNeverBecomeCanon(){
        listOf("无标签的实际正文" to PlotIssue.FORMAT,"【本段概要】只有局部" to PlotIssue.FORMAT,
            "" to PlotIssue.WHITESPACE,"【本段概要】第一版\n【本段概要】第二版\n【全文概要】故事" to PlotIssue.FORMAT,
            ("【本段概要】"+"超".repeat(550)+"\n【全文概要】完整剧情") to PlotIssue.LENGTH).forEach { (text,kind) ->
            assertEquals(kind,(runCatching {parsePlotPair(text)}.exceptionOrNull() as PlotProblem).issue)
        }
    }
    private val FM="```"
}
