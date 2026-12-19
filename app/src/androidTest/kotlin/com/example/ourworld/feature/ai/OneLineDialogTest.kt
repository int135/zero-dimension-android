package com.example.ourworld.feature.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.write.WriteTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The actual entry dialog, with a fake generator and in-memory checkpoint. */
@RunWith(AndroidJUnit4::class)
class OneLineDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun startsWithOriginalCanonAndRequiresExplicitAcceptance() {
        val origin = StorySource("copy", "chat", 9L, 3L, 12L, "角色：阿凛\n概要：去过灯塔\n原文末尾：她拿着钥匙。")
        val goal = Regex("""本次只写约 (\d+) 个汉字""")
        var calls = 0
        var saved: StoryDraft? = null
        var accepted: StoryDraft? = null
        compose.setContent {
            WriteTheme {
                OneLineDialog(online = true, ready = true, toChapter = true,
                    load = { saved }, checkpoint = { saved = it }, clear = { saved = null },
                    source = { origin }, validate = { check(it.source == origin) },
                    generate = { turn ->
                        assertTrue(turn.prompt.contains(origin.facts))
                        assertFalse(turn.prompt.contains("全篇提纲"))
                        val count = checkNotNull(goal.find(turn.prompt)).groupValues[1].toInt()
                        calls++
                        buildString {
                            repeat(count) { append((0x4e10 + ((it + calls * 1105) % 14000)).toChar()) }
                            append("。")
                        }
                    },
                    save = { accepted = it }, onClose = {})
            }
        }
        compose.onNodeWithText("开始续写").assertIsEnabled()
        compose.runOnIdle { assertEquals(0, calls); assertNull(accepted) }
        compose.onNodeWithText("开始续写").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("送至本章草稿").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertEquals(STORY_DEFAULT, checkNotNull(saved).count); assertNull(accepted) }
        compose.onNodeWithText("送至本章草稿").performClick()
        compose.runOnIdle { assertEquals(STORY_DEFAULT, checkNotNull(accepted).count); assertNull(saved) }
    }
}
