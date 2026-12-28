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
            ("【本段概要】完整剧情\n【全文概要】"+"超".repeat(850)) to PlotIssue.FULL_LENGTH).forEach { (text,kind) ->
            assertEquals(kind,(runCatching {parsePlotPair(text)}.exceptionOrNull() as PlotProblem).issue)
        }
    }
    @Test fun chapterThresholdIsSoftAndFullBudgetIsUnchanged() {
        for(n in listOf(514,794,795,850,1400)) {
            val body="章".repeat(n)
            val pair=parsePlotPair("【本段概要】\n$body\n【全文概要】全文")
            assertEquals(body,pair.local)
            assertEquals(n+6,plotSummaryUsed(body))
            assertTrue(validChapterOverview(body))
            val chapter=StoryChapter(AiThread("id","章节"),2,2,body,"","","",1,1,0)
            assertTrue(chapter.overviewCurrent)
        }
        assertEquals(800,CHAPTER_TOKENS)
        assertEquals(850,STORY_TOTAL_TOKENS)
        assertFalse(plotSummaryNearLimit(719,800));assertTrue(plotSummaryNearLimit(720,800))
        val long="字".repeat(3500)
        assertEquals(long,chapterOverviewForModel(long))
        assertEquals("字".repeat(3500),long) // source remains immutable
    }
    @Test fun escapedParagraphsAndLiteralCodeAreDifferent() {
        val want=PlotPair("船靠岸。\n\n收到信。","开始。\n后来。")
        assertEquals(want,parsePlotPair("【本段概要】\\n船靠岸。\\n\\n收到信。\\n【全文概要】\\n开始。\\r\\n后来。"))
        assertEquals(want,parsePlotPair(org.json.JSONObject().put("local","船靠岸。\\n\\n收到信。").put("full","开始。\\n后来。").toString()))
        listOf("他说：“换行标记\\n表示下一行。”","代码：\u0060\\n\u0060。","路径 D:\\资料\\n新项目。","保留\\\\n字面。","~~~\n示例：\\n另一行\n~~~",
          "路径 \\\\server\\资料\\n项目。","普通正文\n换行。").forEach { assertEquals(it,normalizePlotSummary(it)) }
    }
    @Test fun onlySuccessfulCrossingEnqueuesOneReminder() {
        val queue=PlotThresholdNotices()
        val under="章".repeat(790)
        val over="章".repeat(795)
        queue.saved("c:0:1","第1章",under,over)
        assertEquals(1,queue.pending.value.size)
        queue.saved("c:0:1","第1章",under,over)
        queue.saved("c:0:1","第1章",over,over+"更多")
        assertEquals(1,queue.pending.value.size)
        val notice=queue.pending.value.single()
        assertEquals(801,notice.used)
        queue.acknowledge(notice)
        queue.saved("c:0:1","第1章",over,over+"后续")
        assertTrue(queue.pending.value.isEmpty())
        queue.saved("c:0:2","第2章",under,over)
        assertEquals(1,queue.pending.value.size)
    }
    private val FM="```"
}
