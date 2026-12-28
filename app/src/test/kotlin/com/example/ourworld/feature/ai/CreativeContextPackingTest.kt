package com.example.ourworld.feature.ai

import com.example.ourworld.core.data.ApiError
import com.example.write.localai.WritingMode
import com.example.write.localai.earlierPassages
import com.example.write.localai.writingPrompt
import org.junit.Assert.*
import org.junit.Test

class CreativeContextPackingTest {
    private val source = AiThread("unrelated-earlier", "前章")
    private fun pair(userId: Long, user: String, reply: String, complete: Boolean = true) = listOf(
        CreativeMessage(userId, "user", user, true),
        CreativeMessage(userId + 1, "assistant", reply, complete),
    )

    @Test fun knownSplitHistoryPreservesBothCompleteFieldsAndEscapesRegardlessOfFormerBudget() {
        val input=CreativeInput(true,"先听🌙。".repeat(130)+"\n\n【我说】\n非分隔符","将引号“\\\"”和斜线\\\\保留".repeat(60))
        val history=listOf(CreativeMessage(1,"user",input.message(),true,true),CreativeMessage(2,"assistant","回答尾。",true))
        val wire=encodeCreativeTurn(input.scene,input.dialogue)
        for(budget in listOf(140,240,450,6000)) {
            val packet=packCreativeTurn("设定","","本轮不变",history,CreativeCheckpoint(),emptyList(),"",budget)
            val q=packet.messages[1].text
            val json=org.json.JSONObject(q)
            assertTrue(json.getString("scene").isNotBlank() && json.getString("userSpeech").isNotBlank())
            assertEquals(wire,q)
            assertEquals(input.scene,json.getString("scene"))
            assertEquals(input.dialogue,json.getString("userSpeech"))
            assertEquals("本轮不变",packet.messages.last().text)
            assertEquals("回答尾。",packet.messages[2].text)
        }
    }
    @Test fun labelledButOrdinaryOrUnknownHistoryIsNotReinterpreted() {
        val raw="【我说】\n原文以标签起首"
        val plan=packCreativeTurn("","","继续",pair(1,raw,"【我说】\n这也是原文"),CreativeCheckpoint(),emptyList(),"",500)
        assertEquals(listOf(raw,"【我说】\n这也是原文","继续"),plan.messages.map{it.text})
        val legacy="【角色对话】\n旧式分栏"
        val known=listOf(CreativeMessage(1,"user",legacy,true,true),CreativeMessage(2,"assistant","回答",true))
        val p=packCreativeTurn("","","继续",known,CreativeCheckpoint(),emptyList(),"",500)
        assertEquals("旧式分栏",org.json.JSONObject(p.messages.first().text).getString("userSpeech"))
    }

    @Test fun preserveRequestAndLatestStateAfterQuotesEvenWhenEverythingIsLong() {
        val live = """{"scene":"等候黎明","userSpeech":"明天见🌕"}"""
        val state = "已确认：阿霁的外套为灰色。"
        val old = CreativeCheckpoint("旧日穿蓝衣。", 2)
        val packets = pair(1, "过期对白", "旧稿") +
            pair(3, "你在哪里？", "码头"+"冷风".repeat(5000)+"走到了渡口🚢。")
        for (budget in listOf(240, 400, 800, 1800, 6500)) {
            val plan = packCreativeTurn("设定", state, live, packets, old,
                listOf(CreativeReference(source, "高塔".repeat(120))), "码头", budget)
            assertFalse(plan.excerpted)
            assertEquals(listOf("system", "user", "assistant", "user", "assistant", "user"), plan.messages.map { it.role })
            assertTrue(plan.messages.first().text.endsWith(state))
            assertTrue(plan.messages.first().text.contains(old.text))
            assertEquals(packets.map { it.text }, plan.messages.drop(1).dropLast(1).map { it.text })
            assertEquals(live, plan.messages.last().text)
            assertTrue(plan.messages.sumOf { estimateCreativeTokens(it.text) } > budget)
            plan.messages.forEach { assertEquals(it.text, String(it.text.toByteArray(), Charsets.UTF_8)) }
        }
    }

    @Test fun interruptedAndOrphanedTurnsNeverBecomeAReply() {
        val history = pair(1, "未落定", "断在半", false) + pair(3, "正式", "观点") +
            CreativeMessage(5, "user", "只有问题", true)
        val plan = packCreativeTurn("", "", "续写", history, CreativeCheckpoint(), emptyList(), "")
        assertEquals(listOf("正式", "观点", "续写"), plan.messages.map { it.text })
    }

    @Test fun allSelectedCompleteTurnsAndNonduplicateReferencesAreRetainedWithoutPruning() {
        val current = pair(5, "近一", "灰".repeat(80)) + pair(7, "近二", "雪".repeat(80))
        val gap = pair(1, "带走谁？", "阿雨把钥匙藏在石头下。") + pair(3, "天气如何？", "暴风雪".repeat(200) + "他们在栈桥停住。")
        val plan = packCreativeTurn("", "", "继续", gap + current, CreativeCheckpoint(),
            listOf(CreativeReference(source, "干扰参考".repeat(90))), "钥匙", 470)
        assertFalse(plan.excerpted)
        assertEquals(listOf(CreativeReference(source, "干扰参考".repeat(90))), plan.references)
        assertTrue(plan.messages.first().text.contains("干扰参考".repeat(90)))
        assertEquals((gap+current).map { it.text }, plan.messages.drop(1).dropLast(1).map { it.text })
    }

    @Test fun duplicateSearchHitIsNotStoredWhenItsRawTurnFitsNow() {
        val known = CreativeReference(source, "这一条已在连续原文", 2L)
        val cross = CreativeReference(source, "相邻章节")
        val plan = packCreativeTurn("", "", "用户", pair(1, "在吗", "在"),
            CreativeCheckpoint(), listOf(known,cross), "", 1200)
        assertEquals(listOf(cross), plan.references)
        assertTrue(plan.messages.first().text.contains(cross.snippet))
        assertFalse(plan.messages.first().text.contains(known.snippet))
    }

    @Test fun formerlyOversizeLivePromptAndCurrentStateAreBothSentUnmodified() {
        val input = "不要漏掉要求".repeat(500)
        val state = "当前状态".repeat(1200)
        val plan = packCreativeTurn("", state, input, emptyList(), CreativeCheckpoint(), emptyList(), "", 400)
        assertEquals(state, plan.messages.first().text)
        assertEquals(input, plan.messages.last().text)
        assertTrue(plan.messages.sumOf { estimateCreativeTokens(it.text) } > 400)
    }

    @Test fun missingOrMalformedSummaryCannotMoveRawWindowPastItsSource() {
        val good = CreativeCheckpoint("阿青与小舟约定雨后启程。", 4)
        assertEquals(good, good.validated(true))
        assertEquals(CreativeCheckpoint(), good.validated(false))
        for (bad in listOf("", "抱歉，我无法总结", "{broken:true", "旧".repeat(521), "...")) {
            assertEquals(CreativeCheckpoint(), good.copy(text = bad).validated(true))
        }
        assertEquals(18L, CreativeCheckpoint(attempted = 18).validated(false).attempted)
    }

    @Test fun crossChapterSummaryRequiresBothVersionAndUsableContent() {
        val first = StoryChapter(source, 4, 4, "追上轮船", "", "她追上了轮船", "", 2, 2, 0)
        val ok = first.copy(totalKey = first.version(""))
        val current = StoryChapter(AiThread("new", "次章"), 6, 6, "上船", "", "从码头启航", "", 1, 1, 0)
        val ready = current.copy(totalKey = current.version(ok.totalKey))
        fun valid(one: StoryChapter, two: StoryChapter) =
            storyMemoryStatus(listOf(one, two), two.thread.id)?.totalCurrent == true
        assertTrue(valid(ok, ready))
        assertFalse(valid(ok.copy(latest = 5), ready))
        assertFalse(valid(ok, ready.copy(overview = "")))
        assertFalse(valid(ok, ready.copy(total = "抱歉，信息不足。")))
        assertFalse(valid(ok, ready.copy(through = 2)))
        assertEquals(listOf(ok.thread), storyScope(listOf(ok.thread, ready.thread), ready.thread.id))
        assertTrue(storyScope(listOf(ok.thread, ready.thread), "missing").isEmpty())
    }

    @Test fun chapterSelectionKeepsMiddleCluesInSourceOrderAndContinuousTail() {
        val one = "雨夜里她把铜钥匙藏在鱼缸中。"
        val two = "阿北答应只找回一把铜钥匙。"
        val last = "船抵港时，海面一片平静。"
        val text = "雨落满地。".repeat(1200) + one + "一片安静。".repeat(1000) + two + "🌙吹来阵风。".repeat(1000) + last
        for (mode in listOf(WritingMode.CONTINUE, WritingMode.OUTLINE)) {
            val body = writingPrompt(mode, "灰浪", text, "本章提纲：待定", "写铜钥匙").last().text
            assertTrue(one in body && two in body)
            assertTrue(body.indexOf(one) < body.indexOf(two))
            assertTrue(body.endsWith(text))
            assertEquals(body, String(body.toByteArray(), Charsets.UTF_8))
            assertTrue(body.length > 3700)
        }
    }

    @Test fun maximumChapterDeduplicatesOldLinesAndRetainsPromptSpecificClue() {
        val line = "冰面裂开一条缝。"
        val text = line.repeat(20000) + "棕色药瓶在背包最内层。" + line.repeat(10000)
        val clues = earlierPassages(text, "药瓶", 154)
        assertTrue("棕色药瓶在背包最内层。" in clues)
        assertEquals(clues.indexOf(line), clues.lastIndexOf(line))
        assertTrue(clues.length <= 154)
        assertEquals(clues, earlierPassages(text, "药瓶", 154))
    }
    @Test fun automaticOverviewRunsForEachNewCompleteTurnOnlyWhenEnabled() {
        val entry = StoryChapter(source, 20, 4, "旧概要", "", "", "", 0, 2, 0)
        for (rounds in 1..11) {
            assertTrue(entry.copy(completedRounds = rounds).needsOverview(true))
            assertFalse(entry.copy(completedRounds = rounds).needsOverview(false))
        }
        assertFalse(entry.copy(latest = 0, incompleteRounds = 1).needsOverview(true))
        assertFalse(entry.copy(through = 20).needsOverview(true))
        assertTrue(entry.copy(latest = 11, through = 0, overview = "").needsOverview(true))
    }
    @Test fun authorCanRetrieveAReduplicatedNameWithoutPullingInRepeatedPadding() {
        val clue = "思思拿来一束花。"
        val text = "风停了。".repeat(300) + clue + (1..120).joinToString("") { "街边有第$it 棵树。" }
        assertTrue(clue in earlierPassages(text, "思思", 100))
        assertEquals("", earlierPassages("山".repeat(100) + "🌊" + "雨".repeat(1300), "雨".repeat(100), 100))
    }
}
