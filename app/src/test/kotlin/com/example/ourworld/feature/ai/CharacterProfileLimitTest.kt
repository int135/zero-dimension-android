package com.example.ourworld.feature.ai

import com.example.ourworld.core.data.ApiError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CharacterProfileLimitTest {
    @Test fun charactersRatherThanTokensOrUtf16Units() {
        assertEquals(5, characterProfileLength("汉，🚲 \n"))
        val sixHundred = "🚲".repeat(600)
        assertEquals(600, characterProfileLength(sixHundred))
        requireCharacterProfileFits(sixHundred, "林")
        assertEquals(sixHundred, checkedCast(listOf(CastDraft("林", sixHundred)), emptyList()).single().profile)
        assertThrows(ApiError::class.java) { requireCharacterProfileFits(sixHundred + "。", "林") }
    }

    @Test fun excessWhitespaceCannotBypassSaveCheckAndDistinctNamesAreNotPartOfTheCount() {
        val sixHundred = "甲".repeat(599) + "。"
        assertEquals(600, checkedCast(listOf(CastDraft("与简介分开的姓名", sixHundred)), emptyList()).single().profile.length)
        assertThrows(ApiError::class.java) { checkedCast(listOf(CastDraft("林", " " + sixHundred)), emptyList()) }
    }
}
