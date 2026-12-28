package com.example.ourworld.feature.ai

import com.example.ourworld.feature.ai.state.*
import org.junit.Assert.*
import org.junit.Test

class MainlinePromptGroupingTest {
    @Test fun conditionalRulesAndDataStaySeparatedWithoutReinterpretingAuthorText() {
        val roles = listOf(CreativeCharacter("a", "林栀", "喜欢读书"), CreativeCharacter("b", "陈默", "喜欢游戏"))
        val author = "【通用规则】\n用户自己输入的标题\n【角色设定】\n不要吞掉这些文字。" + "完整长篇作者设定。".repeat(1200)
        val history = listOf(CreativeMessage(1, "user", "以前的输入", true), CreativeMessage(2, "assistant", "以前的正文", true))
        for (count in 0..2) for (enabled in listOf(false, true)) for (split in listOf(false, true)) {
            val cast = roles.take(count)
            val baseline = StateBaseline(StateSchema.characterDefaults(), cast.map {
                StateOwner(it.id, it.name, StateScope.Role, StateSnapshot("""{"位置":"图书馆"}"""))
            })
            val snapshot = if (enabled) mainlineStateSnapshot(baseline) else ""
            val state = CreativePromptSections(legacy=snapshot,data=snapshot)
            val characters = creativeCharacterSections(cast, "林栀", history, 1400, state.legacy.isNotBlank())
            val input = if (split) CreativeInput(true, "林栀正在看书。", "你好。") else null
            val narration = if (split) mainlineNovelSections(cast, input, null) else CreativePromptSections()
            val turn = creativeStudioTurn(input?.message() ?: "继续。", input, false).copy(narration = narration.legacy)
            val data = listOf("【创作设定】\n"+author, characters.data).filter(String::isNotBlank).joinToString("\n")
            val plan = packCreativeChatTurn(data, "", turn, state.legacy, history, CreativeCheckpoint(), emptyList(), turn.content,
                grouping = MainlineRules(narration = narration, state = state))
            val system = plan.messages.first().text
            val common = system.substringBefore("【创作设定】")
            assertTrue(common.startsWith("【通用规则】\n"))
            assertEquals(1, common.lineSequence().count { it == MAINLINE_WRITING_RULE })
            assertEquals(1, common.lineSequence().count { it == MAINLINE_DIALOGUE_LAYOUT })
            assertTrue(common.contains(MAINLINE_WRITING_RULE + "\n" + MAINLINE_DIALOGUE_LAYOUT))
            assertEquals(split, common.contains("【本轮分栏输入"))
            assertFalse("你是执笔者" in system || "正文默认排版" in system)
            assertFalse("stateChanges" in common || "statePlan" in common || "【状态协议】" in system)
            assertEquals(enabled && count > 0, system.contains("【当前状态池】"))
            assertEquals(split && count > 1, system.contains("【本轮小说角色映射】"))
            assertFalse(common.contains("喜欢读书"))
            assertTrue(system.contains(author))
            if (enabled && count > 0) assertTrue(system.endsWith(state.data))
            assertEquals(turn.content, plan.messages.last().text)
            assertEquals(history.last().text, plan.messages[2].text)
            assertTrue(plan.messages.sumOf { estimateCreativeTokens(it.text) } > INPUT_BUDGET)
        }
    }

    @Test fun customLockedStateDoesNotAddOutputProtocolAndLegacyStillRendersTheSameRule() {
        val schema = StateSchema(listOf(StateField("secret", "/私事", StateScope.Role, locked = true)))
        val baseline = StateBaseline(schema, listOf(StateOwner("a", "林栀", StateScope.Role, StateSnapshot("""{"私事":"已确认"}"""))))
        val state = stateContextSections(baseline)
        assertTrue(state.rules.contains("所有字段均为只读"))
        assertFalse(state.rules.contains("stateChanges"))
        assertEquals("【当前状态池】\n角色可用路径\n/当前状态 文字（只读）、/私事 文字（只读）\n角色:林栀 {\"私事\":\"已确认\"}", state.data)
        assertEquals(state.legacy, stateContext(baseline))
        val compact = mainlineStateContextSections(baseline)
        assertTrue(compact.rules.isEmpty())
        assertFalse("stateChanges" in compact.data || "【状态协议】" in compact.data)
        assertTrue("角色:林栀 {\"私事\":\"已确认\"}" in compact.data)
        assertFalse("/当前状态" in compact.data)
    }
}
