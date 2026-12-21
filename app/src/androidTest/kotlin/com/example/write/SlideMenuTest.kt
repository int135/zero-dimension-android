package com.example.write

import androidx.compose.ui.test.performScrollTo

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.write.workspace.WorkspaceStore
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Launches the production UI. Run instrumentation only in an isolated test install. */
@RunWith(AndroidJUnit4::class)
class SlideMenuTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val host get() = compose.onNodeWithTag("app-menu-swipe")
    private fun menuItem(label: String) =
        compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("write-drawer")))

    private fun openDrawer() {
        host.performTouchInput {
            swipe(Offset(8.dp.toPx(), center.y), Offset(width * .87f, center.y))
        }
        compose.onNodeWithTag("write-drawer-tools").assertIsDisplayed()
        compose.onNodeWithContentDescription("关闭菜单").assertDoesNotExist()
    }

    private fun closeDrawer() {
        pressBack()
        compose.onNodeWithTag("write-drawer-tools").assertIsNotDisplayed()
    }

    @Test fun libraryHierarchyAndSettingsAreAccessible() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithContentDescription("作品").performClick()
            host.performTouchInput { swipeUp() }
            compose.onNodeWithContentDescription("打开菜单").assertIsDisplayed()
            openDrawer()
            val group = menuItem("作品")
            group.assertIsDisplayed()
            menuItem("创作").assertIsDisplayed()
            menuItem("设定").assertIsDisplayed()
            menuItem("书架").assertIsDisplayed()
            menuItem("游戏").assertIsNotEnabled()
            menuItem("AI 创作").assertIsDisplayed()
            menuItem("多人场景").assertIsDisplayed()
            menuItem("小说章节").assertDoesNotExist()
            menuItem("角色聊天").assertIsDisplayed()
            menuItem("角色").assertIsDisplayed()
            menuItem("世界").performScrollTo().assertIsDisplayed()
            menuItem("文风").performScrollTo().assertIsDisplayed()
            group.performScrollTo()
            menuItem("翻译").assertDoesNotExist()
            group.performClick()
            menuItem("书架").assertDoesNotExist()
            menuItem("游戏").assertDoesNotExist()
            menuItem("AI 创作").assertIsDisplayed()
            menuItem("多人场景").assertIsDisplayed()
            menuItem("角色").assertIsDisplayed()
            val drawer = compose.onNodeWithTag("write-drawer").fetchSemanticsNode().boundsInRoot
            val settings = compose.onNodeWithContentDescription("设置").fetchSemanticsNode().boundsInRoot
            val theme = compose.onNode(hasAnyAncestor(hasTestTag("write-drawer-tools")) and
                (androidx.compose.ui.test.hasContentDescription("切换到日间主题") or
                    androidx.compose.ui.test.hasContentDescription("切换到夜间主题")))
                .fetchSemanticsNode().boundsInRoot
            assertTrue("设置固定在抽屉底部", drawer.bottom - settings.bottom in 0f..with(compose.density) { 14.dp.toPx() })
            assertTrue("工具按旧顺序靠左", theme.left - drawer.left in 0f..with(compose.density) { 16.dp.toPx() })
            assertTrue("两个触区挨着且不重叠", settings.left - theme.right in -1f..2f)
            menuItem("零次元").assertIsDisplayed()
            closeDrawer()
            compose.onNodeWithContentDescription("打开菜单").performClick()
            menuItem("书架").assertDoesNotExist()
            compose.onNodeWithContentDescription("设置").performClick()
            compose.onNodeWithTag("settings.screen").assertIsDisplayed()
            openDrawer()
            closeDrawer()
            compose.onNodeWithText("AI 配置").performClick()
            compose.onNodeWithText("导入模型").assertIsDisplayed()
            val details = compose.onNodeWithText("GGUF", substring = true)
            details.assertDoesNotExist()
            compose.onNodeWithText("如何选择模型？").performClick()
            details.assertExists()
            compose.onNodeWithText("收起说明").performClick()
            details.assertDoesNotExist()
            compose.onNodeWithTag("ai.api").performClick()
            compose.onNodeWithTag("ai.key").assertIsDisplayed()
            compose.onNodeWithTag("ai.local").performClick()
            compose.onNodeWithText("导入模型").assertIsDisplayed()
            compose.onNodeWithTag("model.back").performClick()
            compose.onNodeWithText("作品备份与恢复").assertIsDisplayed()
            compose.onNodeWithText("本机翻译模型").performClick()
            compose.onNodeWithTag("translation.import").assertIsDisplayed()
        }
    }

    // 同一页的左、中、右区域均可开关侧栏，内部页面只由按钮切换。
    @Test fun fullWidthOpensAndShortLeftSwipesCloseAnywhere() {
        ActivityScenario.launch(MainActivity::class.java).use {
            for ((from, x) in listOf(.15f to .40f, .43f to .88f, .75f to .61f)) {
                host.performTouchInput {
                    swipe(Offset(width * from, center.y), Offset(width * .94f, center.y))
                }
                compose.onNodeWithTag("write-drawer-tools").assertIsDisplayed()
                host.performTouchInput {
                    val start = Offset(width * x, center.y)
                    swipe(start, start - Offset(44.dp.toPx(), 0f))
                }
                compose.onNodeWithTag("write-drawer-tools").assertIsNotDisplayed()
            }
        }
    }

    @Test fun aShortSwipeOpensButTapsJitterAndScrollingDoNot() {
        ActivityScenario.launch(MainActivity::class.java).use {
            host.performTouchInput {
                val start = Offset(width * .18f, center.y)
                click(start)
                swipe(start, start + Offset(10.dp.toPx(), 0f), durationMillis = 100)
                swipe(start, start + Offset(20.dp.toPx(), 64.dp.toPx()), durationMillis = 160)
            }
            compose.onNodeWithTag("write-drawer-tools").assertIsNotDisplayed()
            host.performTouchInput {
                val start = Offset(width * .18f, center.y)
                swipe(start, start + Offset(17.dp.toPx(), 1.dp.toPx()), durationMillis = 90)
            }
            compose.onNodeWithTag("write-drawer-tools").assertIsDisplayed()
            closeDrawer()
        }
    }

    @Test fun canCloseWithoutTheTopDismissButton() {
        ActivityScenario.launch(MainActivity::class.java).use {
            openDrawer()
            host.performTouchInput { click(Offset(width * .96f, height * .45f)) }
            compose.onNodeWithTag("write-drawer-tools").assertIsNotDisplayed()
            openDrawer()
            compose.onNodeWithTag("write-drawer").performTouchInput {
                swipe(Offset(width * .82f, height * .35f), Offset(width * .06f, height * .35f))
            }
            compose.onNodeWithTag("write-drawer-tools").assertIsNotDisplayed()
            openDrawer()
            closeDrawer()
        }
    }

    @Test fun globalDrawerWorksInEditorReaderAndStudioWithoutLosingDraft() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = WorkspaceStore(context)
        val bookTitle = "滑动书库测试 " + UUID.randomUUID().toString().take(8)
        val chapterTitle = "第一章"
        val book = store.importBook(bookTitle, listOf(chapterTitle to "初稿"))
        val chapter = store.chapters(book).single().id
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.onNodeWithContentDescription("作品").performClick()
                // 书架从数据库异步加载，等测试书出现后再点击。
                val tag = "library.book." + book
                compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
                compose.onNodeWithTag(tag).performClick()
                // A book with a chapter opens directly in the reader.
                compose.onNodeWithTag("reader.screen").assertIsDisplayed()
                openDrawer()
                pressBack()
                compose.onNodeWithTag("reader.screen").assertIsDisplayed()
                compose.onNodeWithTag("reader.edit").performClick()
                val body = compose.onNodeWithTag("workspace.body")
                body.assertIsDisplayed()
                openDrawer()
                pressBack()
                body.assertIsDisplayed()
                body.performTextReplacement("从编辑器切换前保存的修改")
                openDrawer()
                menuItem("AI 创作").performClick()
                openDrawer()
                menuItem("AI 创作").assertIsDisplayed()
                assertEquals("从编辑器切换前保存的修改", store.chapter(chapter)?.body)
                compose.onNodeWithContentDescription("设置").performClick()
                compose.onNodeWithTag("settings.screen").assertIsDisplayed()
            }
        } finally {
            store.deleteBook(book)
        }
    }
}
