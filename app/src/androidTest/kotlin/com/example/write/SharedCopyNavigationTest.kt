package com.example.write

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ourworld.feature.ai.CreativeStore
import com.example.ourworld.feature.ai.activeCreativeCopy
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.UUID

/** Real navigation, isolated synthetic IDs, no model or API requests. */
@RunWith(AndroidJUnit4::class)
class SharedCopyNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private fun waitNode(m: SemanticsMatcher): SemanticsNodeInteraction {
        compose.waitUntil(10000) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNode(m)
    }
    private fun tag(s: String) = waitNode(hasTestTag(s))
    private fun tap(t: String) = waitNode(hasText(t)).performClick()
    private fun drawer(t: String) {
        waitNode(hasContentDescription("打开菜单") and isEnabled()).performClick()
        waitNode(hasText(t) and hasAnyAncestor(hasTestTag("write-drawer"))).performScrollTo().performClick()
    }
    @Test fun deletingChosenCopyYieldsOneDurableFallbackButReadingPinnedWorkDoesNotSelect() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = CreativeStore.get(context)
        val before = requireNotNull(store.readableDatabase.activeCreativeCopy())
        val id = runBlocking { store.createChapterCopy("临时删除验收 " + UUID.randomUUID().toString().take(6)) }
        val novel = com.example.write.novel.AndroidNovelUiStore(context)
        try {
            runBlocking {
                novel.book(id)
                assertEquals(before, store.readableDatabase.activeCreativeCopy())
                assertEquals(id, novel.choose(id).copyId)
                assertEquals(id, store.selected())
                store.removeCopy(id)
                val fallback = requireNotNull(store.readableDatabase.activeCreativeCopy())
                assertTrue(fallback.explicit)
                assertNotEquals(id, fallback.id)
                assertEquals(fallback.id, novel.book(null).copyId)
                assertEquals(fallback.id, com.example.write.world.WorldDatabase(store).read().activeId)
                assertEquals(fallback.id, store.copiesWithSelection().single { it.second }.first.id)
            }
        } finally {
            runBlocking { store.select(before.id); store.removeCopy(id) }
            if (!before.explicit) store.writableDatabase.execSQL("UPDATE copies SET selected=0 WHERE id=?", arrayOf(before.id))
        }
    }

    @Test fun copyFollowsCreativeTabsAndSettingsButPrivateDraftStaysInOriginalCopy() {
        val store = CreativeStore.get(InstrumentationRegistry.getInstrumentation().targetContext)
        val before = requireNotNull(store.readableDatabase.activeCreativeCopy())
        val suffix = UUID.randomUUID().toString().take(6)
        val na = "庭院-" + suffix; val nb = "海港-" + suffix
        val a = runBlocking { store.createChapterCopy(na) }; val b = runBlocking { store.createChapterCopy(nb) }
        try {
            val ra = runBlocking { requireNotNull(store.saveCharacter(a,null,"林青","测试 A")).id }
            val rb = runBlocking { requireNotNull(store.saveCharacter(b,null,"林青","测试 B")).id }
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                tag("creative.pick-copy").performClick(); tap(na)
                waitNode(hasContentDescription("选择或编辑副本：" + na))
                tag("creative.tab.CONTACTS").performClick()
                tag("contacts.more").performClick(); tag("contacts.story").performClick()
                tag("creative.story.auto").assertIsEnabled(); tap("返回")
                tag("contacts.role." + ra).performClick()
                waitNode(hasTestTag("contacts.input") and isEnabled()).performTextInput("庭院里的草稿")
                tag("creative.tab.WORLD").performClick()
                waitNode(hasContentDescription("选择副本：" + na))
                tag("world.more").performClick(); tag("world.story").performClick()
                tag("creative.story.auto").assertIsEnabled(); tap("返回")
                tag("world.pick-copy").performClick(); tap(nb)
                waitNode(hasContentDescription("选择副本：" + nb))
                tag("creative.tab.CONTACTS").performClick(); tag("contacts.role." + rb).performClick()
                waitNode(hasTestTag("contacts.input") and isEnabled())
                compose.onNodeWithText("庭院里的草稿").assertDoesNotExist()
                tag("contacts.change-copy").performClick(); tag("contacts.copy." + a).performClick()
                tag("contacts.role." + ra).performClick(); waitNode(hasText("庭院里的草稿"))
                drawer("角色")
                waitNode(hasContentDescription("选择副本：" + na))
                tag("creative.settings.pick-copy").performClick(); tap(nb)
                waitNode(hasContentDescription("选择副本：" + nb))
                drawer("主线"); waitNode(hasContentDescription("选择或编辑副本：" + nb))
                tag("creative.more").performClick(); tag("creative.story").performClick()
                tag("creative.story.auto").assertIsEnabled(); tap("返回")
                waitNode(hasTestTag("creative.role-memory") and isEnabled()).assertIsNotSelected().performClick()
                waitNode(hasTestTag("creative.role-memory") and isSelected() and isEnabled())
                activity.recreate()
                waitNode(hasContentDescription("选择或编辑副本：" + nb))
                waitNode(hasTestTag("creative.role-memory") and isSelected() and isEnabled()).performClick()
                tap("取消")
                tag("creative.role-memory").assertIsSelected().performClick()
                tap("关闭并清空")
                waitNode(hasTestTag("creative.role-memory") and isNotSelected() and isEnabled())
                assertEquals(b, runBlocking { store.selected() })
            }
        } finally {
            runBlocking { store.select(before.id); store.removeCopy(a); store.removeCopy(b) }
            if (!before.explicit) store.writableDatabase.execSQL("UPDATE copies SET selected=0 WHERE id=?", arrayOf(before.id))
        }
    }
}
