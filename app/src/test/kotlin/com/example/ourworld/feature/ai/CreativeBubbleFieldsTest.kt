package com.example.ourworld.feature.ai

import org.junit.Assert.*
import org.junit.Test

class CreativeBubbleFieldsTest {
    @Test fun authenticSplitInputUsesQuietTitlesAndKeepsBothFieldsExactly() {
        val scene = "展示原稿：\n\n【我说】\n原句\n\n\\【角色对话】\n标记 🐉"
        val speech = "【场景与动作】\n这是我念的原文。\n\n【我说】\n再见。"
        val wire = CreativeInput(true, scene, speech).message()
        val saved = AiMessage("user", wire, id = 12, splitInput = true)
        val pending = AiMessage("user", wire, splitInput = true)
        for (message in listOf(saved, pending)) {
            assertEquals(listOf(CreativeBubbleField("scene", "场景与动作", scene),
                CreativeBubbleField("speech", "我", speech)), message.creativeBubbleFields())
            assertEquals(wire, message.text)
        }
    }

    @Test fun oneFieldAndKnownLegacyLabelsRemainSupportedWithoutBlankHeadings() {
        assertEquals(listOf(CreativeBubbleField("speech", "我", "  你好。\n")),
            AiMessage("user", "【角色对话】\n  你好。\n", splitInput = true).creativeBubbleFields())
        assertEquals(listOf(CreativeBubbleField("scene", "场景与动作", "天亮了。")),
            AiMessage("user", "【场景与动作】\n天亮了。", splitInput = true).creativeBubbleFields())
        assertTrue(AiMessage("user", "【我说】\n", splitInput = true).creativeBubbleFields().isEmpty())
    }

    @Test fun plainAndUnknownRowsAndAssistantNeverHaveTheirLiteralBracketsRemoved() {
        val literal = "【我说】\n这是一段原文，不是标签。"
        for (flag in listOf(false, null)) {
            assertTrue(AiMessage("user", literal, splitInput = flag).creativeBubbleFields().isEmpty())
        }
        assertTrue(AiMessage("assistant", literal, splitInput = true).creativeBubbleFields().isEmpty())
        assertTrue(AiMessage("user", "普通文本", splitInput = true).creativeBubbleFields().isEmpty())
    }
}
