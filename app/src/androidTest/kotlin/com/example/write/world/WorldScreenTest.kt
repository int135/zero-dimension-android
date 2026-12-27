package com.example.write.world

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.runtime.CompositionLocalProvider
import com.example.write.ToolbarProbe
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.write.WriteTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Compose UI, mocked model and isolated copy. No API or personal data. */
@RunWith(AndroidJUnit4::class)
class WorldScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun emptyNewCopyCreatesAndDeletesAnOrdinaryNamedScene() {
        val dark = androidx.compose.runtime.mutableStateOf(false)
        val store=object:WorldStore {
            @Volatile var current=World("empty","空副本")
            override suspend fun read()=WorldBook(listOf(current), current.id, explicitlySelected=true)
            override suspend fun select(id:String)=Unit
            override fun commit(before:World,after:World) { check(before==current);current=after }
        }
        val repo=WorldRepository(store) { error("Scene management must not invoke a model") }
        compose.setContent {
            val scope=rememberCoroutineScope()
            val ui=remember { WorldController(scope,WorldDrafts(),repo) }
            LaunchedEffect(ui){ui.load()}
            WriteTheme(dark=dark.value) {
                com.example.write.WritePageSurface(creative=true) { WorldContent(ui,{},{}) }
            }
        }
        fun waitFor(matcher:SemanticsMatcher)=compose.waitUntil(5000){ compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        waitFor(hasTestTag("world.new-place-empty") and isEnabled())
        compose.onNodeWithTag("world.pick-chat").assertIsNotEnabled()
        compose.onNodeWithTag("world.draft").assertIsNotEnabled()
        compose.onNodeWithTag("world.pick-place").performClick()
        compose.onNodeWithText("主线",substring=false).assertDoesNotExist()
        compose.onNodeWithText("暂无场景，可新建一个地点开始创作。").assertExists()
        compose.onNodeWithContentDescription("关闭面板").performClick()
        compose.onNodeWithTag("world.new-place-empty").performClick()
        compose.onNodeWithTag("world.name").performTextReplacement("工会")
        compose.onNodeWithTag("world.confirm").performClick()
        waitFor(hasTestTag("world.pick-chat") and isEnabled())
        assertEquals(listOf("工会"),store.current.places)
        assertEquals("工会",store.current.place)
        fun capture(label: String) {
            compose.waitForIdle()
            val bitmap=compose.onNodeWithTag("world.screen").captureToImage().asAndroidBitmap()
            val cache=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            java.io.File(cache,"zero-scene-preview-"+label+".png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
            }
            bitmap.recycle()
        }
        compose.onNodeWithContentDescription("场景：工会").assertIsDisplayed()
        capture("day")
        compose.runOnIdle { dark.value=true }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("场景：工会").assertIsDisplayed()
        compose.onNodeWithTag("world.pick-chat").assertIsEnabled()
        assertEquals("工会",store.current.place)
        capture("night")
        compose.onNodeWithTag("world.pick-place").performClick()
        compose.onNodeWithContentDescription("删除场景：工会").performClick()
        compose.onNodeWithTag("world.confirm").performClick()
        waitFor(hasTestTag("world.new-place") and isEnabled())
        compose.onNodeWithText("主线",substring=false).assertDoesNotExist()
        compose.onNodeWithContentDescription("关闭面板").performClick()
        waitFor(hasTestTag("world.new-place-empty") and isEnabled())
        assertTrue(store.current.places.isEmpty())
        assertTrue(store.current.conversations.isEmpty())
    }

    @Test fun oneOverlayOnChatCanvasWithIndependentSessionsExplicitSendAndRewind() {
        val store = object : WorldStore {
            @Volatile var current = World("copy", "游戏原型", places = listOf(WorldPresets.main), roles = listOf(
                WorldRole("小白", "负责美术", "artist"), WorldRole("小蓝", "负责策划", "designer"),
            ), mainline = "虚构测试：曾经约好画素描。")
            override suspend fun read() = WorldBook(listOf(current), current.id)
            override suspend fun select(id: String) = Unit
            override fun commit(before: World, after: World) { check(before == current); current = after }
        }
        val firstReplyGate = CompletableDeferred<Unit>()
        val model = object : WorldModel {
            @Volatile var calls = 0
            override val online = false
            override suspend fun complete(request: WorldRequest): String {
                calls++
                if (calls == 1) firstReplyGate.await()
                val reply = "我来画草图 $calls。"
                return """{"replies":[{"name":"小白","text":"$reply"}]}"""
            }
        }
        val repository = WorldRepository(store) { model }
        val toolbar = ToolbarProbe()
        compose.setContent {
            val scope = rememberCoroutineScope()
            val ui = remember { WorldController(scope, WorldDrafts(), repository) }
            LaunchedEffect(ui) { ui.load() }
            WriteTheme {
                CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides toolbar) {
                    WorldContent(ui, {}, {})
                }
            }
        }
        fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
        fun click(text: String) { waitFor(hasText(text)); compose.onNodeWithText(text).performClick() }
        fun verifyComposer(split: Boolean, action: String) {
            fun bounds(tag: String) = compose.onNodeWithTag("world.$tag").fetchSemanticsNode().boundsInRoot
            // 键盘收起时三个独立查询可能跨越布局帧，等整组边界同时满足再继续。
            compose.waitUntil(5000) {
                val field = bounds(if (split) "scene-draft" else "draft")
                val frame = bounds("composer")
                val button = bounds(action)
                kotlin.math.abs(frame.left - field.left) <= 1f && kotlin.math.abs(frame.right - field.right) <= 1f &&
                    button.right <= field.right && button.left > field.center.x &&
                    button.top >= field.top && button.bottom <= field.bottom
            }
            compose.onNodeWithTag(if (split) "world.draft" else "world.scene-draft").assertDoesNotExist()
        }
        fun pick(tag: String) {
            waitFor(hasTestTag("world.pick-" + tag) and isEnabled())
            compose.onNodeWithTag("world.pick-" + tag).performClick()
        }
        compose.onNodeWithTag("world.draft").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("world.pick-place").assertIsNotEnabled()
        pick("copy")
        click("游戏原型")
        compose.onNodeWithTag("world.draft").assertIsDisplayed().assertIsNotEnabled()
        pick("place")
        compose.onAllNodesWithTag("world.overlay").assertCountEquals(1)
        compose.onNodeWithTag("world.draft").assertExists()
        compose.onNodeWithText("学校").assertDoesNotExist()
        compose.onNodeWithContentDescription("时间与足迹").assertDoesNotExist()
        compose.onNodeWithTag("world.new-place").performClick()
        compose.onAllNodesWithTag("world.overlay").assertCountEquals(1)
        compose.onNodeWithContentDescription("返回面板").performClick()
        compose.onNodeWithTag("world.new-place").assertIsDisplayed().performClick()
        compose.onNodeWithTag("world.name").performTextReplacement("工作室")
        click("小白")
        compose.onNodeWithTag("world.confirm").performClick()
        waitFor(hasContentDescription("场景：工作室"))
        compose.onNodeWithTag("world.draft").assertIsNotEnabled()
        pick("chat")
        click("会话 1")
        waitFor(hasTestTag("world.draft") and isEnabled())
        compose.onNodeWithTag("world.draft").performTextReplacement("先画哪个页面？")
        val memory = compose.onNodeWithTag("world.role-memory")
        memory.assertIsNotSelected().performClick()
        waitFor(hasTestTag("world.role-memory") and isSelected() and isEnabled())
        memory.performClick()
        click("取消")
        memory.assertIsSelected().performClick()
        click("关闭并清空")
        waitFor(hasTestTag("world.role-memory") and isNotSelected() and isEnabled())
        compose.onNodeWithTag("world.draft").assertTextContains("先画哪个页面？")
        assertEquals(0, model.calls)
        verifyComposer(split = false, action = "send")
        compose.onNodeWithTag("world.send").performClick()
        try {
            waitFor(hasTestTag("world.stop"))
            verifyComposer(split = false, action = "stop")
            compose.onNodeWithTag("world.split").assertIsNotEnabled()
        } finally {
            firstReplyGate.complete(Unit)
        }
        waitFor(hasText("我来画草图 1。"))
        compose.onNodeWithTag("world.plot-reference").performClick()
        compose.onNodeWithText("参考概要").assertIsDisplayed()
        compose.onNodeWithText("虚构测试：曾经约好画素描。").assertIsDisplayed()
        click("关闭")
        assertEquals(1,model.calls)
        compose.onNodeWithTag("world.draft").performTextReplacement("未发送草稿")
        compose.onNodeWithTag("world.composer-tools").assertIsDisplayed()
        val tools = compose.onNodeWithTag("world.composer-tools").fetchSemanticsNode().boundsInRoot
        val size = with(compose.density) { 48.dp.toPx() }
        if (tools.width + 1 >= size * 6) {
            val positions = listOf("pick-place", "pick-chat", "invite", "role-memory", "more").map { id ->
                compose.onNodeWithTag("world.$id").fetchSemanticsNode().boundsInRoot
            }
            assertEquals(tools.left, positions.first().left, 1f)
            positions.zipWithNext().forEach { (left, right) -> assertEquals(left.right, right.left, 1f) }
            positions.forEach { assertEquals(size, it.width, 1f) }
            // 键盘动画会整体移动工具栏和输入框，每次比较都重新读取二者的位置。
            compose.waitUntil(5000) {
                compose.onNodeWithTag("world.composer-tools").fetchSemanticsNode().boundsInRoot.bottom <=
                    compose.onNodeWithTag("world.draft").fetchSemanticsNode().boundsInRoot.top
            }
        }
        compose.onNodeWithTag("world.split").performClick()
        compose.onNodeWithTag("world.scene-draft").performTextReplacement("故事里的门缓缓打开")
        verifyComposer(split = true, action = "send")
        compose.onNodeWithTag("world.split").performClick()
        compose.onNodeWithTag("world.draft").assertTextContains("未发送草稿")
        compose.onNodeWithTag("world.scene-draft").assertDoesNotExist()
        compose.onNodeWithTag("world.split").performClick()
        compose.onNodeWithTag("world.scene-draft").assertTextContains("故事里的门缓缓打开")
        compose.onNodeWithTag("world.split").performClick()
        compose.onNodeWithContentDescription("操作").performClick()
        click("共同进度")
        compose.onAllNodesWithTag("world.overlay").assertCountEquals(1)
        compose.onNodeWithText("我来画草图 1。").assertExists()
        compose.onNodeWithTag("world.draft").assertTextContains("未发送草稿")
        compose.onNodeWithContentDescription("返回面板").performClick()
        click("续写")
        waitFor(hasText("我来画草图 2。"))
        pick("chat")
        compose.onNodeWithTag("world.new-chat").performClick()
        compose.onNodeWithTag("world.name").performTextReplacement("第二段")
        compose.onNodeWithTag("world.confirm").performClick()
        waitFor(hasTestTag("world.draft") and isEnabled())
        compose.onNodeWithText("我来画草图 1。").assertDoesNotExist()
        compose.onNodeWithTag("world.invite").performClick()
        click("小蓝")
        compose.onNodeWithTag("world.confirm").performClick()
        waitFor(hasTestTag("world.draft") and isEnabled())
        compose.onNodeWithContentDescription("查看继承记忆").assertDoesNotExist()
        compose.onNodeWithTag("world.memory").assertDoesNotExist()
        compose.onNodeWithTag("world.more").performClick()
        compose.onNodeWithTag("world.memory").assertTextEquals("继承剧情").assertIsDisplayed().performClick()
        compose.onAllNodesWithTag("world.overlay").assertCountEquals(1)
        compose.onNodeWithTag("world.inherited-overview").assertTextEquals("虚构测试：曾经约好画素描。")
        click("小蓝")
        compose.onNodeWithTag("world.inherited-overview").assertTextEquals("虚构测试：曾经约好画素描。")
        compose.onNodeWithContentDescription("返回面板").performClick()
        compose.onNodeWithText("继承剧情").assertIsDisplayed()
        compose.onNodeWithContentDescription("关闭面板").performClick()
        pick("chat")
        click("会话 1")
        waitFor(hasText("我来画草图 2。"))
        compose.onNodeWithTag("world.draft").assertTextContains("未发送草稿")
        pick("chat")
        compose.onNodeWithContentDescription("编辑会话：会话 1").performClick()
        click("删除会话")
        compose.onAllNodesWithTag("world.overlay").assertCountEquals(1)
        compose.onNodeWithText("确认删除").assertIsDisplayed()
        compose.onNodeWithContentDescription("关闭面板").performClick()
        compose.onNodeWithTag("world.draft").assertTextContains("未发送草稿")
        assertEquals(2, store.current.turns.size)
        // 长按操作现在由系统浮动工具栏展示，从实际菜单项执行撤回。
        compose.onNodeWithText("先画哪个页面？").performTouchInput { longClick() }
        compose.waitUntil(5000) { toolbar.provider != null }
        compose.runOnIdle { toolbar.choose("撤回并编辑") }
        compose.onNodeWithTag("world.confirm").performClick()
        waitFor(hasTestTag("world.draft") and hasText("先画哪个页面？"))
        compose.onNodeWithText("我来画草图 1。").assertDoesNotExist()
        assertEquals(2, model.calls)
        assertEquals(0, store.current.turns.size)
        pick("chat")
        compose.onNodeWithContentDescription("编辑会话：会话 1").performClick()
        click("删除会话")
        compose.onNodeWithTag("world.confirm").performClick()
        waitFor(hasTestTag("world.draft") and isNotEnabled())
        compose.onNodeWithText("会话 1").assertDoesNotExist()
        compose.onNodeWithText("第二段").assertExists()
        compose.onNodeWithContentDescription("关闭面板").performClick()
        pick("place")
        compose.onNodeWithContentDescription("删除场景：工作室").performClick()
        compose.onNodeWithTag("world.confirm").performClick()
        waitFor(hasTestTag("world.pick-chat") and isNotEnabled())
        assertEquals(listOf(WorldPresets.main), store.current.places)
    }

    @Test fun trailingButtonsManageOnlyTheirOwnRowAndKeepCurrentConversation() {
        val main = WorldPresets.main
        val side = "海边"
        val a = WorldConversation("a", main, "当前", listOf("r"), 0)
        val b = WorldConversation("b", main, "要编辑的", listOf("r"), 0)
        val c = WorldConversation("c", side, "海边记录", emptyList(), 0)
        val seed = World("copy", "合成副本", roles=listOf(WorldRole("阿青","测试","r")),
            places=listOf(main,side), place=main, savedConversations=listOf(a,b,c),
            selectedConversations=mapOf(main to a.id, side to c.id), usesSavedConversations=true,
            turns=listOf(WorldTurn("old",main,"留下这一轮",emptyList(),1,"",listOf("r"),a.id)),
            tick=1)
        val store = object : WorldStore {
            @Volatile var current = seed
            override suspend fun read() = WorldBook(listOf(current),current.id,explicitlySelected=true)
            override suspend fun select(id: String) = Unit
            override fun commit(before: World, after: World) { check(before == current); current=after }
        }
        val drafts=WorldDrafts()
        val other=seed.copy(selectedConversations=seed.selectedConversations + (main to b.id))
        drafts[seed] = WorldDraft("当前草稿"); drafts[other] = WorldDraft("另一份草稿")
        compose.setContent {
            val scope=rememberCoroutineScope()
            val ctrl=remember { WorldController(scope,drafts,WorldRepository(store) { error("管理不调用模型") }) }
            LaunchedEffect(ctrl) { ctrl.load() }; WriteTheme { WorldContent(ctrl,{}) }
        }
        fun tag(id: String)=compose.onNodeWithTag("world.$id")
        fun icon(desc: String)=compose.onNodeWithContentDescription(desc)
        fun waitFor(m: SemanticsMatcher)=compose.waitUntil(7000) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
        waitFor(hasTestTag("world.draft") and isEnabled())
        tag("more").performClick()
        for (removed in listOf("删除场景","删除会话","重命名会话","在场角色","会话操作"))
            compose.onNodeWithText(removed).assertDoesNotExist()
        for (kept in listOf("操作","共同进度","续写","指定回应","继承剧情")) compose.onNodeWithText(kept).assertExists()
        icon("关闭面板").performClick()
        tag("pick-chat").performClick()
        icon("编辑会话：要编辑的").assertWidthIsEqualTo(48.dp).performClick()
        compose.onNodeWithText("重命名会话").performClick()
        tag("name").performTextReplacement("新的名字")
        tag("confirm").performClick()
        waitFor(hasContentDescription("编辑会话：新的名字"))
        assertEquals(a.id,store.current.activeConversationId)
        assertEquals("另一份草稿", drafts[other].text)
        icon("编辑会话：新的名字").performClick()
        compose.onNodeWithText("删除会话").performClick()
        compose.onNodeWithText("会话「新的名字」",substring=true).assertExists()
        icon("返回面板").performClick()
        assertTrue(store.current.conversations.any { it.id == b.id })
        compose.onNodeWithText("删除会话").performClick()
        tag("confirm").performClick()
        waitFor(hasContentDescription("编辑会话：当前"))
        icon("编辑会话：新的名字").assertDoesNotExist()
        assertEquals(a.id,store.current.activeConversationId)
        assertEquals("",drafts[other].text)
        icon("关闭面板").performClick()
        tag("pick-place").performClick()
        // An existing real scene called 主线 is an ordinary scene, not a reserved placeholder.
        icon("删除场景：主线").assertWidthIsEqualTo(48.dp).assertIsEnabled()
        icon("删除场景：海边").assertWidthIsEqualTo(48.dp).performClick()
        compose.onNodeWithText("场景「海边」",substring=true).assertExists()
        tag("confirm").performClick()
        waitFor(hasText("＋ 新建场景"))
        assertEquals(listOf(main), store.current.places)
        icon("关闭面板").performClick()
        tag("draft").assertIsEnabled().assertTextContains("当前草稿")
        assertEquals(listOf(a.id), store.current.conversations.map { it.id })
        assertEquals(seed.turns,store.current.turns)
        assertEquals(seed.tick,store.current.tick)
    }

    @Test fun toolbarLetsPlayerInviteAndDismissIncludingLastRoleWithoutTouchingDraftsOrHistory() {
        val main = WorldPresets.main
        val a = WorldRole("阿青", "看守灯塔", "a")
        val b = WorldRole("小雪", "医生", "b")
        val old = WorldTurn("past", main, "天亮了吗？", listOf(WorldReply(a.name, "天亮了。", a.id, "")), 1, "",
            listOf(a.id), "first")
        val seed = World("copy", "合成副本", places = listOf(main), roles = listOf(a, b), turns = listOf(old), tick = 1,
            savedConversations = listOf(WorldConversation("first", main, "当前会话", listOf(a.id), 0),
                WorldConversation("other", main, "另一次会话", listOf(b.id), 0)),
            selectedConversations = mapOf(main to "first"), usesSavedConversations = true).refreshMemories()
        val store = object : WorldStore {
            @Volatile var now = seed
            override suspend fun read() = WorldBook(listOf(now), now.id, explicitlySelected = true)
            override suspend fun select(id: String) = Unit
            override fun commit(before: World, after: World) { check(before == now); now = after }
        }
        val drafts = WorldDrafts().also { it[seed] = WorldDraft("原话草稿", targetId = a.id, scene = "动作草稿") }
        compose.setContent {
            val scope = rememberCoroutineScope()
            val ui = remember { WorldController(scope, drafts, WorldRepository(store) { error("邀请不调用模型") }) }
            LaunchedEffect(ui) { ui.load() }
            WriteTheme { WorldContent(ui, {}) }
        }
        val invite = compose.onNodeWithTag("world.invite")
        fun open() {
            compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("world.invite") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            invite.assertWidthIsEqualTo(48.dp).performClick()
        }
        fun row(id: String, action: String) = compose.onNodeWithTag("world.cast." + id).assertTextContains(action)
        fun save(ids: List<String>) {
            compose.onNodeWithTag("world.confirm").performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithTag("world.overlay").fetchSemanticsNodes().isEmpty() &&
                store.now.present.map { it.id } == ids }
        }
        // Dismissing a staged invitation makes no change. On save, a newcomer does not witness the past.
        open(); row("b", "邀请").performClick()
        compose.onNodeWithContentDescription("关闭面板").performClick()
        assertEquals(listOf("a"), store.now.present.map { it.id })
        open(); row("b", "邀请").performClick(); save(listOf("a","b"))
        open(); row("a", "离开").performClick(); save(listOf("b"))
        assertEquals(null, drafts[store.now].targetId)
        assertEquals("动作草稿", drafts[store.now].scene)
        open(); row("b", "离开").performClick(); save(emptyList())
        compose.onNodeWithTag("world.send").assertIsNotEnabled()
        compose.onNodeWithTag("world.draft").assertIsNotEnabled()
        open(); row("a", "邀请").performClick(); save(listOf("a"))
        compose.onNodeWithTag("world.draft").assertIsEnabled().assertTextContains("原话草稿")
        assertEquals(listOf(old), store.now.turns)
        assertEquals(listOf(b.id), store.now.presentIn("other").map { it.id })
        assertEquals(1L, store.now.tick)
    }
}
