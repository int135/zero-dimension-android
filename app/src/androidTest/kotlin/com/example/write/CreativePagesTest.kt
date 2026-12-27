package com.example.write

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CreativePagesTest {
    @get:Rule val compose = createEmptyComposeRule()
    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun enter() {
        compose.onNodeWithContentDescription("创作").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodes(hasTestTag("creative.pick-copy") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }
    private fun active(page: String) = node("creative.tab." + page).assertIsSelected()
    private fun drag(a: Float, b: Float) = node("app-menu-swipe").performTouchInput {
        swipe(Offset(width*a, height*.44f), Offset(width*b, height*.44f), 240)
    }

    @Test fun copyManagerInHeaderAndMoreMenuInComposer() {
        ActivityScenario.launch(MainActivity::class.java).use {
            enter()
            active("STUDIO")
            node("creative.input").assertIsDisplayed()
            compose.onNodeWithText("从一个角色或故事开场").assertDoesNotExist()
            node("creative.tab.CREATIVE_CONFIG").assertDoesNotExist()
            node("creative.tab.NOVEL").assertDoesNotExist()
            compose.onNodeWithContentDescription("切换到小说章节").assertDoesNotExist()
            listOf("聊天", "主线", "场景").forEach { label ->
                compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("creative.tabs"))).assertDoesNotExist()
                compose.onNodeWithContentDescription("切换到$label").assertIsDisplayed()
            }
            listOf("角色聊天", "AI 创作", "多人场景").forEach { old ->
                compose.onNodeWithContentDescription("切换到$old").assertDoesNotExist()
            }
            // 顶栏选择副本，输入栏只留角色记忆和更多菜单等会话工具。
            node("creative.one-line").assertDoesNotExist()
            node("creative.continue").assertDoesNotExist()
            node("creative.roles").assertDoesNotExist()
            compose.onNodeWithContentDescription("快捷续写").assertDoesNotExist()
            node("creative.input").performTextReplacement("还没发送的剧情")
            // 编辑草稿时软键盘会移动工具栏。按菜单按钮的点击语义触发，避免使用移动中的旧坐标。
            val more = compose.onNode(hasTestTag("creative.more") and hasAnyAncestor(hasTestTag("creative.composer-tools")))
            more.assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(5000) { node("creative.continue").isDisplayed() && node("creative.roles").isDisplayed() }
            node("creative.story").assertIsDisplayed().assertTextEquals("剧情概要")
            node("creative.continue").assertIsDisplayed().assertTextEquals("快捷续写")
            node("creative.roles").assertIsDisplayed().assertTextEquals("角色设定").performClick()
            compose.waitUntil(5000) { compose.onAllNodes(hasText("新增角色")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("新增角色").assertIsDisplayed()
            compose.onNodeWithText("关闭").performClick()
            node("creative.input").assertTextContains("还没发送的剧情").performTextClearance()
            more.assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(5000) { node("creative.one-line").isDisplayed() }
            node("creative.one-line").assertIsDisplayed().performClick()
            compose.waitUntil(5000) { compose.onNodeWithText("取消").isDisplayed() }
            compose.onNodeWithText("一句话写作").assertIsDisplayed()
            compose.onNodeWithText("取消").performClick()
            compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("creative.role-memory") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasTestTag("creative.role-memory") and hasAnyAncestor(hasTestTag("creative.composer-tools"))).assertIsDisplayed()
            compose.onNode(hasTestTag("creative.pick-copy") and hasAnyAncestor(hasTestTag("creative.tabs"))).assertIsDisplayed().performClick()
            compose.onNodeWithText("创作副本", substring = false, useUnmergedTree = true).assertExists()
            compose.onNodeWithText("新建副本").assertIsDisplayed()
            compose.onNodeWithText("关闭").performClick()
            compose.onNodeWithContentDescription("创作设定").assertDoesNotExist()
            compose.onNodeWithContentDescription("打开菜单").performClick()
            compose.onNode(hasText("角色") and hasAnyAncestor(hasTestTag("write-drawer"))).performClick()
            compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("creative.settings.screen")).fetchSemanticsNodes().isNotEmpty() }
            node("creative.settings.screen").assertIsDisplayed()
            node("creative.settings.pick-copy").assertIsDisplayed()
            node("creative.tabs").assertDoesNotExist()
            pressBack()
            active("STUDIO")
        }
    }

    @Test fun pagesChangeOnlyOnTapAndDrawerOpensAcrossTheWidth() {
        ActivityScenario.launch(MainActivity::class.java).use {
            enter()
            active("STUDIO") // Fresh bottom-bar entry still opens the editor.
            fun centerX(page: String) = node("creative.tab.$page").fetchSemanticsNode().boundsInRoot.center.x
            assertTrue(centerX("CONTACTS") < centerX("STUDIO") && centerX("STUDIO") < centerX("WORLD"))
            node("creative.tab.NOVEL").assertDoesNotExist()
            for (from in listOf(.10f, .46f, .78f)) {
                drag(from, from + .17f)
                node("write-drawer-tools").assertIsDisplayed()
                pressBack()
                active("STUDIO")
            }
            drag(.86f,.27f)
            active("STUDIO")
            node("creative.tab.WORLD").performTouchInput {
                swipe(center, center - Offset(width * .30f, 0f), 160)
            }
            active("STUDIO") // A short drag that ends inside an inactive icon is not a tap.
            node("creative.tab.WORLD").performClick()
            active("WORLD")
            node("world.pick-copy").assertIsDisplayed()
            drag(.72f,.26f)
            active("WORLD")
            node("creative.tab.CONTACTS").performClick()
            active("CONTACTS")
            drag(.35f,.80f)
            node("write-drawer-tools").assertIsDisplayed()
            compose.onNode(hasText("小说章节") and hasAnyAncestor(hasTestTag("write-drawer"))).assertDoesNotExist()
            compose.onNode(hasText("聊天") and hasAnyAncestor(hasTestTag("write-drawer"))).performClick()
            active("CONTACTS")
            node("creative.tab.STUDIO").performClick()
            active("STUDIO")
            compose.onNodeWithContentDescription("历史对话").performClick()
            compose.onNodeWithText("创作目录").assertIsDisplayed()
            compose.onNodeWithText("已成章").performClick()
            node("novel.screen").assertIsDisplayed()
            node("novel.copy").assertIsDisplayed()
            pressBack()
            active("STUDIO")
            node("creative.input").performTouchInput { swipeLeft(); swipeRight() }
            node("write-drawer-tools").assertIsNotDisplayed()
            active("STUDIO")
        }
    }
}
