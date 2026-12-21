package com.example.write

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.feature.ai.CreativeStore
import com.example.ourworld.feature.ai.activeCreativeCopy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Production settings UI against an isolated synthetic copy; no AI calls. */
@RunWith(AndroidJUnit4::class)
class CreativeConfigurationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun settingsExplicitlySelectsTheSameCopyForChat() {
        val store = CreativeStore.get(InstrumentationRegistry.getInstrumentation().targetContext)
        val previous = requireNotNull(store.readableDatabase.activeCreativeCopy())
        val label = "验证副本 " + UUID.randomUUID().toString().take(6)
        val copy = runBlocking { store.createChapterCopy(label) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                fun openPage(name: String) {
                    compose.onNodeWithContentDescription("打开菜单").performClick()
                    compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("write-drawer"))).performScrollTo().performClick()
                }
                fun waitTag(tag: String): SemanticsNodeInteraction {
                    compose.waitUntil(7000) { compose.onNodeWithTag(tag).isDisplayed() }
                    return compose.onNodeWithTag(tag)
                }
                openPage("角色")
                waitTag("creative.settings.pick-copy").performClick()
                waitTag("creative.settings.copies")
                compose.onNodeWithText(label).performClick()
                compose.waitUntil(7000) { compose.onNodeWithText("新增角色").isDisplayed() }
                compose.onNodeWithText("AI 批量生成").performClick()
                waitTag("cast.generate").assertIsDisplayed()
                compose.onNodeWithText("载入副本 · $label").assertIsDisplayed()
                compose.onNodeWithContentDescription("关闭批量生成").performClick()
                openPage("世界")
                waitTag("creative.world").performTextReplacement("虚构世界测试")
                openPage("文风")
                waitTag("creative.style").performTextReplacement("句子简短")
                waitTag("creative.settings.save").performClick()
                compose.waitUntil(5000) { compose.onNodeWithText("已保存，下次创作时生效").isDisplayed() }
                openPage("世界")
                waitTag("creative.world").assertTextContains("虚构世界测试")
                val config = runBlocking { store.writingSettings(copy) }
                assertEquals("虚构世界测试", config.world)
                assertEquals("句子简短", config.style)
                compose.onNodeWithText("自动更新剧情概要").assertDoesNotExist()
                assertEquals(copy, runBlocking { store.selected() })
            }
        } finally {
            runBlocking { store.select(previous.id); store.removeCopy(copy) }
            if (!previous.explicit) store.writableDatabase.execSQL("UPDATE copies SET selected=0 WHERE id=?", arrayOf(previous.id))
        }
    }
}
