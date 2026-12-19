package com.example.ourworld.feature.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CreativeInputTest {
    @Test fun mySpeechRemainsMySpeechEvenWithDialogueLikeText() {
        val line = "【小蓝】：“我想回家。”\n\n【场景与动作】\n只是我念出的原文。"
        val input = CreativeInput(split = true, dialogue = line)
        assertEquals("【我说】\n$line", input.message())
        assertEquals(input, restoreCreativeInput(input.message()))
    }

    @Test fun directionAndSpeechStaySeparate() {
        val input = CreativeInput(true, "让小蓝说「等等我」", "我马上回来。")
        assertEquals("【场景与动作】\n让小蓝说「等等我」\n\n【我说】\n我马上回来。", input.message())
        assertEquals(input, restoreCreativeInput(input.message()))
        assertTrue(isSplitCreativeMessage(input.message()))
    }

    @Test fun acceptsBothGenerationsOfDialogueLabels() {
        for (label in listOf("【角色对话】", "【我说】")) {
            val line = "$label\n你好。"
            assertTrue(isSplitCreativeMessage(line))
            assertEquals(CreativeInput(true, dialogue = "你好。"), restoreCreativeInput(line))
            assertEquals(CreativeInput(true, "天亮了。", "你好。"), restoreCreativeInput("【场景与动作】\n天亮了。\n\n$line"))
        }
        assertFalse(isSplitCreativeMessage("小蓝说：你好。"))
    }

    @Test fun onlySceneDoesNotInventSpeechAndOnlySpeechDoesNotInventDirection() {
        assertEquals("【场景与动作】\n天亮了。", CreativeInput(true, "天亮了。", "  ").message())
        assertEquals("【我说】\n你好。", CreativeInput(true, " ", "你好。").message())
        assertEquals("", CreativeInput(true, " ", "\n").message())
    }

    @Test fun quotedFieldDelimitersAndBackslashesSurviveRollback() {
        val scene = "展示原稿：\n\n【我说】\n原句\n\n\\【角色对话】\n标记\n\n【角色对话】"
        val input = CreativeInput(true, scene, "小蓝：\n你好。\n\n【我说】\n再见。")
        assertEquals(input, restoreCreativeInput(input.message()))
        assertEquals(input.copy(dialogue = ""), restoreCreativeInput(input.copy(dialogue = "").message()))
    }
}
