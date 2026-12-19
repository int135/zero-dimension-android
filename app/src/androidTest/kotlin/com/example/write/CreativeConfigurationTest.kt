package com.example.write

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
                compose.onNodeWithContentDescription("打开菜单").performClick()
                compose.onNode(hasText("创作设定") and hasAnyAncestor(hasTestTag("write-drawer"))).performClick()
                compose.waitUntil(timeoutMillis = 3_000) {
                    compose.onAllNodes(hasTestTag("creative.settings.sections")).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("creative.settings.copies").assertDoesNotExist()
                for (name in listOf("角色设定", "剧情概要", "世界观与文风")) {
                    compose.onNodeWithText(name).assertIsDisplayed()
                }
                compose.onNodeWithTag("creative.settings.pick-copy").performClick()
                compose.waitUntil(timeoutMillis = 3_000) {
                    compose.onAllNodes(hasTestTag("creative.settings.copies")).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("creative.settings.copies").assertIsDisplayed()
                compose.onNodeWithText(label).performClick()
                compose.onNodeWithTag("creative.settings.sections").assertIsDisplayed()
                for (name in listOf("角色设定", "剧情概要", "世界观与文风")) {
                    compose.onNodeWithText(name).assertIsDisplayed()
                }
                compose.onNodeWithText("角色设定").performClick()
                compose.waitUntil(timeoutMillis = 3_000) {
                    compose.onAllNodes(hasText("新增角色")).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("新增角色").assertIsDisplayed()
                compose.onNodeWithText("记忆引用").assertDoesNotExist()
                compose.onNodeWithText("关闭").performClick()
                compose.onNodeWithText("角色记忆").assertDoesNotExist()
                assertEquals(copy, runBlocking { store.selected() })
            }
        } finally {
            runBlocking { store.select(previous.id); store.removeCopy(copy) }
            if (!previous.explicit) store.writableDatabase.execSQL("UPDATE copies SET selected=0 WHERE id=?", arrayOf(previous.id))
        }
    }
}
