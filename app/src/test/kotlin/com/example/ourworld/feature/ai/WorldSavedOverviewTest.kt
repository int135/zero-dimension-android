package com.example.ourworld.feature.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class WorldSavedOverviewTest {
    private val earlier = StoryChapter(AiThread("a", "一"), 8, 8, "第一章的角色在灯塔见面", "", "",
        "", 2, 2, 0)
    private val later = StoryChapter(AiThread("b", "二"), 12, 12, "第二章闻到雨味", "", "", "", 2, 2, 0)

    @Test fun inheritsOnlyVersionValidSavedFullOverviewAndHonorsExplicitEmpty() {
        assertEquals("", latestSavedFullOverview(listOf(earlier, later)))
        val first = earlier.copy(totalKey = earlier.version(""), total = "此前全文概要。")
        val second = later.copy(totalKey = later.version(first.totalKey), total = "当前全文概要。\n叙述保持一致。")
        assertEquals(first.total, latestSavedFullOverview(listOf(first, later)))
        assertEquals(second.total, latestSavedFullOverview(listOf(first, second)))
        assertEquals("", latestSavedFullOverview(listOf(first, second.copy(total = ""))))
        assertEquals(first.total, latestSavedFullOverview(listOf(first, second.copy(latest = 13))))
        assertEquals("", latestSavedFullOverview(listOf(first.copy(latest = 7, through = 6), second)))
    }
}
