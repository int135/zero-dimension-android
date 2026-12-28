package com.example.ourworld.feature.ai

import org.junit.Assert.*
import org.junit.Test

class CreativePromptFreedomTest {
    private val roles = listOf(CreativeCharacter("a", "小蓝", "守灯人"), CreativeCharacter("b", "小白", "医生"))
    private val old = "【小蓝】：“灯亮了。”"
    private val history = listOf(CreativeMessage(1, "user", "发生了什么？", true), CreativeMessage(2, "assistant", old, true))

    private fun request(style: String, turn: CreativeTurnEnvelope, ending: String = "", state: String = ""): PackedTurn {
        val cast = creativeCharacterSections(roles, turn.content, history, 900, state.isNotEmpty())
        val before = listOf(style.takeIf(String::isNotBlank)?.let { "【创作设定】\n$it" }.orEmpty(), cast.data).filter(String::isNotBlank).joinToString("\n")
        return packCreativeChatTurn(before, ending, turn, state, history, CreativeCheckpoint(), emptyList(), turn.content)
    }

    @Test fun freeformLiveTextAndLargeSelectedHistoryAreBothPreserved() {
        val long = "写下文本。".repeat(3000) + "结尾"
        val turn = CreativeTurnEnvelope(long, "")
        val prior = listOf(CreativeMessage(1, "user", "开端。", true), CreativeMessage(2, "assistant", "已发生。".repeat(3000)+old, true))
        val plan = packCreativeChatTurn("身份", "", turn, "", prior, CreativeCheckpoint(), emptyList(),
            long, freeformTurnBudget(INPUT_BUDGET,long))
        assertEquals(long,plan.messages.last().text)
        assertEquals(prior.last().text, plan.messages.single { it.role == "assistant" }.text)
        assertTrue(plan.messages.dropLast(1).sumOf { estimateCreativeTokens(it.text) } > INPUT_BUDGET)
    }

    @Test fun defaultLayoutAddsNoSpeakerLabelsAndLeavesHistoryAlone() {
        val turn = CreativeTurnEnvelope("接着讲。", "")
        val messages = request("", turn).messages
        val sections = creativeCharacterSections(roles, turn.content, history, 900, false)
        assertEquals(mainlineRuleBlock(listOf(MAINLINE_WRITING_RULE, MAINLINE_DIALOGUE_LAYOUT)) + "\n" + sections.data, messages.single { it.role == "system" }.text)
        assertEquals(old, messages.single { it.role == "assistant" }.text)
        assertEquals("接着讲。", messages.last().text)
    }

    @Test fun explicitAuthorLayoutRemainsUnchangedInItsOwnBlock() {
        val turn = CreativeTurnEnvelope("写灯塔重逢。", "")
        for (style in listOf("采用第一人称，不加发言人标签。", "用剧本格式，小蓝：台词。", "使用【角色名】标记每段直接引语。", "全篇使用第三人称视角。")) {
            val system = request(style, turn).messages.single { it.role == "system" }.text
            val cast = creativeCharacterSections(roles, turn.content, history, 900, false)
            assertEquals(mainlineRuleBlock(listOf(MAINLINE_WRITING_RULE, MAINLINE_DIALOGUE_LAYOUT)) + "\n【创作设定】\n" + style + "\n" + cast.data, system)
            assertTrue(style in system)
            assertFalse("正文默认排版" in system || "正文默认视角" in system)
            assertTrue("小白" in system && "守灯人" in system)
        }
    }

    @Test fun layoutIsScopedToProseForAnyCastAndContainsOnlyConfirmedStateData() {
        val turns = listOf(creativeStudioTurn("写雨。", null, false),
            creativeStudioTurn("不用上传的显示文本", CreativeInput(true, "下起雨。", "你好。"), false),
            creativeStudioTurn("接着写。", null, true))
        for (turn in turns) for (count in 0..2) for (state in listOf("", "【当前状态池】\n角色:小蓝 {}")) {
            val cards = roles.take(count)
            val cast = creativeCharacterSections(cards, turn.content, emptyList(), 400, state.isNotBlank()).data
            val narration = if (turn.guidance.isNotEmpty()) mainlineNovelSections(cards, null, null) else CreativePromptSections()
            val packed = packCreativeChatTurn(cast, "", turn, state, emptyList(), CreativeCheckpoint(), emptyList(), "",
                grouping = MainlineRules(narration = narration))
            val system = packed.messages.first().text
            assertTrue(MAINLINE_WRITING_RULE in system)
            assertFalse("stateChanges" in system || "statePlan" in system || "【状态协议】" in system)
            assertEquals(1, system.lineSequence().count { it == MAINLINE_DIALOGUE_LAYOUT })
            assertFalse("你是执笔者" in system || "正文默认排版" in system)
            assertEquals(turn.content, packed.messages.last().text)
            if (state.isNotEmpty()) assertTrue(system.endsWith(state))
        }
        val technical = packCreativeTurn("", "仅返回 JSON。", "提取资料", emptyList(), CreativeCheckpoint(), emptyList(), "")
        assertFalse("正文默认排版" in technical.messages.first().text)
        assertFalse("正文默认视角" in technical.messages.first().text)
    }

    @Test fun firstPersonDefaultDoesNotDependOnTheCopyOrItsNumberOfCharacters() {
        val copies = listOf(
            "灯塔副本" to listOf(CreativeCharacter("a", "小蓝", "灯塔守护者")),
            "雨夜副本" to listOf(CreativeCharacter("b", "林秋", "店主"), CreativeCharacter("c", "顾言", "客人"))
        )
        for ((world, copyCards) in copies) for (count in 0..copyCards.size) {
            val turn = creativeStudioTurn("继续。", null, false)
            val cast = creativeCharacterSections(copyCards.take(count), turn.content, history, 400, false).data
            val before = listOf(world, cast).filter(String::isNotBlank).joinToString("\n")
            val packed = packCreativeChatTurn(before, "", turn, "", history, CreativeCheckpoint(), emptyList(), "")
            val system = packed.messages.single { it.role == "system" }.text
            assertTrue("以用户本人为“我”的第一人称视角叙述" in system)
            assertTrue("旁白提及其他角色时一律使用角色名" in system)
            assertTrue("对白按实际说话人自然使用“我”和“你”" in system)
            assertTrue(world in system)
            assertEquals(old, packed.messages.single { it.role == "assistant" }.text)
        }
    }

    @Test fun splitInputPreservesDistinctFieldsAndAuthorDirection() {
        val turn = creativeTurnEnvelope("显示文本", CreativeInput(true, "用第三人称写。", "我知道。")) { a,b -> "scene=$a|userSpeech=$b" }
        val messages = request("", turn).messages
        assertEquals("scene=用第三人称写。|userSpeech=我知道。", messages.last().text)
        assertTrue("用户本人已说出口的原话" in messages.single { it.role == "system" }.text)
        assertFalse("已命名角色开口时" in messages.single { it.role == "system" }.text)
    }

    @Test fun continuationKeepsEndingStateAndOriginalPriorResponseWithoutPinningSpeaker() {
        val turn = CreativeTurnEnvelope("接着本轮已有剧情续写。", "")
        val system = request("自由叙述。", turn, "既有结尾：雨停了。", "已知状态：伤已愈。").messages.single { it.role == "system" }.text
        assertTrue("既有结尾：雨停了。" in system && "已知状态：伤已愈。" in system)
        assertFalse("明确标出的唯一说话人" in system || "换人说话另起一段" in system)
    }

    @Test fun interactiveTurnsKeepPlayerViewpointWithoutChangingDialogueOrHistory() {
        val cast = listOf(CreativeCharacter("1","林秋","店主"), CreativeCharacter("2","顾言","客人"))
        val prior = listOf(CreativeMessage(1,"user","你好。",true),
            CreativeMessage(2,"assistant","我看着你说：“我记得。”",true))
        val scene = CreativeInput(true,scene = "说出了自己的名字。")
        val speech = CreativeInput(true,dialogue = "我在这里。")
        val both = CreativeInput(true,scene = "顾言向我招手。",dialogue = "林秋，我来了。")
        for (input in listOf(scene, speech, both, null)) {
            val turn = creativeStudioTurn(input?.message() ?: "继续写。",input,input == null)
            for (state in listOf("", "【当前状态池】\n角色:林秋 {}")) {
                val cards = creativeCharacterSections(cast,turn.content,prior,600,state.isNotBlank()).data
                val plan = packCreativeChatTurn(cards,"",turn,state,prior,CreativeCheckpoint(),emptyList(),"")
                val system = plan.messages.first().text
                assertTrue("林秋" in system && "顾言" in system && "小蓝" !in system)
                assertTrue("以用户本人为“我”的第一人称视角叙述" in system)
                assertTrue("旁白提及其他角色时一律使用角色名" in system)
                assertTrue("引号内的对白按实际说话人" in system)
                assertFalse("stateChanges" in system || "statePlan" in system)
                assertEquals(prior.last().text,plan.messages[2].text)
                assertEquals(listOf("system","user","assistant","user"),plan.messages.map { it.role })
                if (input == null) {
                    assertEquals("继续写。",plan.messages.last().text)
                    assertFalse("userSpeech" in system)
                } else {
                    assertTrue("主语省略" in system)
                    assertEquals(encodeCreativeTurn(input.scene,input.dialogue),plan.messages.last().text)
                }
            }
        }
    }

    @Test fun previouslyOversizeProfilesAreSentVerbatimWithoutCrowdingOutOthers() {
        val cards = listOf(CreativeCharacter("1","林秋","守灯人".repeat(300)),
            CreativeCharacter("2","顾言","旅客".repeat(400)))
        val packed = creativeCharacterContext(cards,"林秋抬头。",emptyList(),140,false)
        assertTrue(estimateCreativeTokens(packed) > 1450)
        assertTrue("【林秋】\n"+cards[0].profile in packed)
        assertTrue("【顾言】\n"+cards[1].profile in packed)
    }
}
