package com.example.write.contacts

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.write.CreativeNav
import com.example.write.LocalCreativeNav
import com.example.write.Page
import com.example.write.WriteTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContactUiTest {
    @get:Rule val ui = createComposeRule()
    private fun node(tag: String) = ui.onNodeWithTag(tag)
    private fun waitFor(m: SemanticsMatcher) = ui.waitUntil(8000) { ui.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }

    @Test fun avatarKeepsOneVisibleCharacter() {
        assertEquals("阿", contactInitial("  阿青"))
        assertEquals("👩🏽‍🔬", contactInitial("👩🏽‍🔬小夏"))
        assertEquals("e\u0301", contactInitial("e\u0301va"))
        assertEquals("·", contactInitial("  "))
    }

    @Test fun bubblesDistinguishBothSpeakersAndUndoIsIconOnlyInBothThemes() {
        val dark=androidx.compose.runtime.mutableStateOf(false)
        val peer=Peer("demo","role")
        var opens = 0
        val turns=listOf(ContactTurn("a","早安，今天打算去图书馆吗？","嗯，想先去看看新书。晚一点可以一起散步。"),
            ContactTurn("b","那我在窗边等你。","好呀，等我。"))
        val port=object : InboxPort {
            override suspend fun copies()=listOf(ContactCopy("demo","测试副本",true))
            override suspend fun select(copy: String) = Unit
            override suspend fun roles(id: String)=listOf(ContactRole("role","小满"))
            override suspend fun open(peer: Peer): ContactChat { opens++; return ContactChat(turns,"") }
            override suspend fun draft(peer: Peer,text: String)=Unit
            override suspend fun send(peer: Peer,text: String,requestId: String): ContactChat=error("no model")
            override suspend fun delete(peer: Peer,requestIds: Set<String>): ContactChat=error("should not delete")
        }
        ui.setContent {
            val scope=rememberCoroutineScope()
            val threads=remember { mutableMapOf<Peer,PrivateThread>() }
            WriteTheme(dark=dark.value) {
                com.example.write.WritePageSurface(creative=true) {
                    CompositionLocalProvider(LocalCreativeNav provides CreativeNav(Page.CONTACTS,{},{})) {
                        ContactContent(port) { p -> threads.getOrPut(p) { PrivateThread(p,port,scope) } }
                    }
                }
            }
        }
        waitFor(hasTestTag("contacts.role.role"))
        node("contacts.role.role").performClick()
        waitFor(hasTestTag("contacts.bubble.role.b"))
        fun assertLayout() {
            val me=node("contacts.bubble.user.b").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val them=node("contacts.bubble.role.b").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val undo=node("contacts.recall.b").assertIsDisplayed().assertHasClickAction()
                .assert(hasContentDescription("撤回本回合")).fetchSemanticsNode().boundsInRoot
            org.junit.Assert.assertTrue(me.left > them.left && me.right > them.right)
            org.junit.Assert.assertTrue(undo.right <= me.left + 1)
            org.junit.Assert.assertTrue(undo.width + 1 >= with(ui.density) { 48.dp.toPx() })
            ui.onNodeWithText("撤回",substring=false).assertDoesNotExist()
        }
        // This screenshot contains only the synthetic test peer and two sample turns.
        fun capture(label: String) {
            ui.waitForIdle()
            val bitmap=node("contacts.screen").captureToImage().asAndroidBitmap()
            val folder=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            java.io.File(folder,"zero-chat-preview-"+label+".png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
            }
            bitmap.recycle()
        }
        assertLayout(); capture("day")
        ui.runOnIdle { dark.value=true }
        ui.waitForIdle()
        assertLayout(); capture("night")
        ui.runOnIdle { assertEquals("Theme changes must not reopen or reset the thread", 1, opens) }
        node("contacts.recall.b").performClick()
        waitFor(hasText("撤回该回合？"))
        ui.onNodeWithText("取消").performClick()
        node("contacts.bubble.user.b").assertIsDisplayed()
        node("contacts.bubble.role.b").assertIsDisplayed()
    }

    @Test fun historyManagerConfirmsIndividualBatchAndClearWithoutAffectingDraft() {
        val peer = Peer("a","one")
        val initial = (1..3).map { ContactTurn(it.toString(),"user"+it,"reply"+it) }
        val rows = mutableMapOf(peer to ContactChat(initial,"unsent"))
        val calls = mutableListOf<Set<String>>()
        val port=object : InboxPort {
            override suspend fun copies()=listOf(ContactCopy("a","庭院",true))
            override suspend fun select(copy: String) = Unit
            override suspend fun roles(id: String)=listOf(ContactRole("one","阿青"))
            override suspend fun open(peer: Peer)=rows.getValue(peer)
            override suspend fun draft(peer: Peer,text: String) { rows[peer]=open(peer).copy(draft=text) }
            override suspend fun send(peer: Peer,text: String,requestId: String): ContactChat = error("no model")
            override suspend fun delete(peer: Peer,requestIds: Set<String>): ContactChat {
                calls += requestIds
                return open(peer).let { it.copy(turns=it.turns.filterNot { turn -> turn.id in requestIds }) }.also { rows[peer]=it }
            }
        }
        ui.setContent {
            val scope=rememberCoroutineScope()
            val threads=remember { mutableMapOf<Peer,PrivateThread>() }
            WriteTheme { ContactContent(port) { p -> threads.getOrPut(p) { PrivateThread(p,port,scope) } } }
        }
        waitFor(hasTestTag("contacts.role.one"))
        node("contacts.role.one").performClick()
        waitFor(hasTestTag("contacts.recall.3"))
        node("contacts.recall.3").performClick()
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle { assertEquals(0,calls.size) }
        node("contacts.recall.3").performClick()
        node("contacts.delete.confirm").performClick()
        ui.waitUntil(7000) { ui.onAllNodesWithTag("contacts.recall.3").fetchSemanticsNodes().isEmpty() }
        node("contacts.manage").performClick()
        waitFor(hasTestTag("contacts.manage.dialog"))
        node("contacts.select.1").performClick()
        node("contacts.deleteSelected").performClick()
        node("contacts.delete.confirm").performClick()
        ui.waitUntil(7000) { ui.onAllNodesWithTag("contacts.select.1").fetchSemanticsNodes().isEmpty() }
        node("contacts.clearHistory").performClick()
        node("contacts.delete.confirm").performClick()
        waitFor(hasText("暂无聊天记录。"))
        ui.onNodeWithText("关闭").performClick()
        node("contacts.input").assertTextContains("unsent")
        ui.runOnIdle {
            assertEquals(listOf(setOf("3"),setOf("1"),setOf("2")),calls)
            assertEquals(ContactChat(emptyList(),"unsent"),rows.getValue(peer))
        }
    }

    @Test fun selectCopyThenRecipient_draftRetryAndReplyStayWithRecipient() {
        val recipients = mapOf("a" to listOf(ContactRole("one","阿青"), ContactRole("two","小夏")),
            "b" to listOf(ContactRole("one","阿青")))
        val gate = CompletableDeferred<Unit>()
        val attempts = mutableListOf<Pair<Peer,String>>()
        val rows = mutableMapOf<Peer,ContactChat>()
        var chosen: String? = null
        val port = object : InboxPort {
            override suspend fun select(copy: String) { chosen = copy }
            override suspend fun copies() = listOf(ContactCopy("a","庭院",chosen == "a"), ContactCopy("b","港口",chosen == "b"))
            override suspend fun roles(id: String) = recipients.getValue(id)
            override suspend fun open(peer: Peer) = rows[peer] ?: ContactChat(emptyList(),"")
            override suspend fun draft(peer: Peer,text: String) { rows[peer] = open(peer).copy(draft = text) }
            override suspend fun send(peer: Peer,text: String,requestId: String): ContactChat {
                attempts += peer to requestId
                if (attempts.size == 1) error("mock unavailable")
                gate.await()
                return ContactChat(open(peer).turns + ContactTurn(requestId,text,"你好，今天过得怎么样？"),"")
                    .also { rows[peer] = it }
            }
            override suspend fun delete(peer: Peer, requestIds: Set<String>): ContactChat =
                open(peer).let { chat -> chat.copy(turns=chat.turns.filterNot { it.id in requestIds }).also { rows[peer]=it } }
        }
        ui.setContent {
            val scope = rememberCoroutineScope()
            val threads = remember { mutableMapOf<Peer,PrivateThread>() }
            WriteTheme {
                CompositionLocalProvider(LocalCreativeNav provides CreativeNav(Page.CONTACTS,{},{})) {
                    ContactContent(port) { p -> threads.getOrPut(p) { PrivateThread(p,port,scope) } }
                }
            }
        }
        waitFor(hasText("选择副本")); ui.onNodeWithText("阿青").assertDoesNotExist()
        ui.onNodeWithText("选择副本").performClick()
        node("contacts.copy.a").performClick(); waitFor(hasTestTag("contacts.role.one"))
        node("contacts.role.one").performClick(); waitFor(hasTestTag("contacts.input") and isEnabled())
        ui.onNodeWithContentDescription("切换到场景与动作").assertDoesNotExist()
        ui.onNodeWithContentDescription("切换到我说").assertDoesNotExist()
        node("contacts.input").performTextInput("在吗")
        node("contacts.send").performClick()
        waitFor(hasText("重新发送")); node("contacts.input").assertTextContains("在吗")
        ui.onNodeWithText("重新发送").performClick()
        waitFor(hasText("对方正在输入…")); node("contacts.back").performClick()
        node("contacts.role.two").performClick(); waitFor(hasTestTag("contacts.input") and isEnabled())
        node("contacts.input").performTextInput("给小夏的草稿")
        ui.runOnIdle { gate.complete(Unit) }
        ui.onNodeWithText("你好，今天过得怎么样？").assertDoesNotExist()
        node("contacts.back").performClick(); node("contacts.role.one").performClick()
        waitFor(hasText("你好，今天过得怎么样？"))
        node("contacts.input").assert(hasSetTextAction())
        node("contacts.send").assertIsNotEnabled()
        node("contacts.back").performClick(); node("contacts.role.two").performClick()
        waitFor(hasText("给小夏的草稿"))
        node("contacts.change-copy").performClick(); node("contacts.copy.b").performClick()
        waitFor(hasTestTag("contacts.role.one")); node("contacts.role.two").assertDoesNotExist()
        node("contacts.role.one").performClick(); waitFor(hasTestTag("contacts.input") and isEnabled())
        ui.onNodeWithText("在吗").assertDoesNotExist()
        ui.onNodeWithText("你好，今天过得怎么样？").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(2,attempts.size)
            assertEquals(attempts.first(),attempts.last())
            assertEquals("给小夏的草稿",rows[Peer("a","two")]?.draft)
        }
    }
}
