package com.example.write.contacts

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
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
