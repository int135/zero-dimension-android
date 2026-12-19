package com.example.ourworld.feature.ai

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ComposerTurnTest {
    // 检查实际模型请求体，避免用界面上可读的标签代替字段验证。
    private fun payload(input: CreativeInput): JSONObject {
        val turn = input.turn()
        return JSONObject(creativeTurnEnvelope(turn.message(), turn, ::encodeCreativeTurn).content)
    }

    @Test fun speechAloneHasNoSceneEvenIfItContainsLabels() {
        val words = "【场景与动作】\n我只是引用。"
        val body = payload(CreativeInput().edit(false, words))
        assertEquals(words, body.getString("userSpeech"))
        assertFalse(body.has("scene"))
    }

    @Test fun sceneOnlyIsAllowedAndDoesNotInventSpeech() {
        val input = CreativeInput().edit(true, "雨停了。").edit(false, "  ")
        assertTrue(input.hasText)
        assertFalse(payload(input).has("userSpeech"))
        assertEquals("雨停了。", payload(input).getString("scene"))
    }

    @Test fun switchBackAndLongPastePreservesBothWithoutSilentRejection() {
        val first = CreativeInput().edit(false, "原话").edit(true, "开门。")
        val edited = first.edit(false, "我回来了。")
        val body = payload(edited)
        assertEquals("我回来了。", body.getString("userSpeech"))
        assertEquals("开门。", body.getString("scene"))
        val paste = "甲".repeat(9000) + "末尾"
        val longTurn = edited.edit(true, paste)
        assertEquals(paste, payload(longTurn).getString("scene"))
        assertEquals("我回来了。", payload(longTurn).getString("userSpeech"))
        assertEquals(edited.turn(), restoreCreativeInput(edited.turn().message()))
        assertFalse(edited.clearFields().hasText)
    }

    @Test fun unrelatedLegacyDraftIsNeverSilentlyCombined() {
        val previous = LocalAiEditor(null, "旧草稿", CreativeInput(true, scene = "夜幕降临。"))
        val restored = previous.forComposer()
        assertEquals("旧草稿", restored.draft)
        assertFalse(payload(restored.creativeInput).has("userSpeech"))
        val ordinary = LocalAiEditor(null, "旧草稿").forComposer()
        assertEquals("旧草稿", ordinary.creativeInput.dialogue)
        assertEquals("", ordinary.draft)
    }
}
