package com.example.write

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.ourworld.feature.ai.CreativeStore
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import java.util.UUID
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeTabsTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun tab(name: String) = compose.onNodeWithContentDescription(name)

    @Test fun studioKeepsBothDraftsAcrossBottomNavigation() {
        val store = CreativeStore.get(InstrumentationRegistry.getInstrumentation().targetContext)
        val previous = runBlocking { store.selected() }
        val testCopy = runBlocking { store.createChapterCopy("导航草稿测试 " + UUID.randomUUID()) }
        try {
            runBlocking { store.select(testCopy) }
            ActivityScenario.launch(MainActivity::class.java).use {
                fun openChat() {
                    tab("创作").performClick()
                    compose.onNodeWithTag("creative.tab.STUDIO").assertIsSelected()
                    compose.waitUntil(8_000) {
                        compose.onAllNodes(hasTestTag("creative.input") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                }
                openChat()
                val field = compose.onNodeWithTag("creative.input")
                val bar = compose.onNodeWithTag("home.tabs").assertIsDisplayed().assertHeightIsEqualTo(48.dp)
                org.junit.Assert.assertTrue(field.fetchSemanticsNode().boundsInRoot.bottom <= bar.fetchSemanticsNode().boundsInRoot.top)
                val bounds = field.fetchSemanticsNode().boundsInRoot
                val mode = compose.onNodeWithTag("creative.split").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val send = compose.onNodeWithTag("creative.send").fetchSemanticsNode().boundsInRoot
                org.junit.Assert.assertTrue(mode.left > bounds.left && mode.top >= bounds.top && mode.bottom <= bounds.bottom &&
                    mode.right <= send.left + 1 && send.right <= bounds.right)
                compose.onNode(hasTestTag("creative.split") and hasAnyAncestor(hasTestTag("creative.composer-tools"))).assertDoesNotExist()
                field.performTextReplacement("我回来了")
                field.assertTextContains("我回来了")
                tab("切换到场景与动作").assertIsEnabled().performClick()
                tab("切换到我说").assertExists()
                field.performTextReplacement("风停了")
                field.assertTextContains("风停了")
                tab("个人").performClick()
                compose.onNodeWithTag("settings.screen").assertIsDisplayed()
                openChat()
                field.assertTextContains("我回来了").performTextReplacement("")
                tab("切换到场景与动作").performClick()
                field.assertTextContains("风停了").performTextReplacement("")
                tab("作品").performClick()
                compose.onNodeWithTag("library.new").assertIsDisplayed()
            }
        } finally {
            runBlocking {
                store.select(previous)
                store.removeCopy(testCopy)
            }
        }
    }

    @Test fun tapsSwitchAndToolsReturnToTheSameTab() {
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            tab("创作").assertIsSelected()
            compose.onNodeWithTag("creative.tab.STUDIO").assertIsSelected()
            tab("作品").performClick().assertIsSelected()
            compose.onNodeWithTag("library.new").assertIsDisplayed()
            tab("创作").performClick().assertIsSelected()
            compose.onNodeWithTag("creative.tab.WORLD").performClick()
            compose.onNodeWithTag("home.tabs").assertIsDisplayed()
            tab("创作").assertIsSelected()
            pressBack()
            tab("创作").assertIsSelected()
            tab("个人").performClick().assertIsSelected()
            compose.onNodeWithTag("settings.screen").assertIsDisplayed()
            activity.recreate()
            tab("个人").assertIsSelected()
            tab("作品").performClick().assertIsSelected()
            compose.onNodeWithTag("library.new").assertIsDisplayed()
        }
    }

    // 即使底栏的起点在左侧五分之一内，也只允许点按。
    @Test fun onlyContentSwipesOpenTheDrawer() {
        ActivityScenario.launch(MainActivity::class.java).use {
            tab("作品").performClick()
            tab("创作").performTouchInput {
                swipe(Offset(width * .2f, center.y), Offset(width * .8f, center.y))
            }
            tab("作品").assertIsSelected()
            tab("创作").performClick()
            val bar = compose.onNodeWithTag("home.tabs")
            bar.performTouchInput { swipeRight() }
            bar.performTouchInput { swipeLeft() }
            tab("创作").assertIsSelected()
            compose.onNodeWithTag("write-drawer-tools").assertIsNotDisplayed()
            compose.onNodeWithTag("app-menu-swipe").performTouchInput {
                swipe(Offset(8.dp.toPx(), center.y), Offset(width * .87f, center.y))
            }
            compose.onNodeWithTag("write-drawer-tools").assertIsDisplayed()
            compose.onNode(hasText("书架") and hasAnyAncestor(hasTestTag("write-drawer"))).performClick()
            tab("作品").assertIsSelected()
        }
    }
}
