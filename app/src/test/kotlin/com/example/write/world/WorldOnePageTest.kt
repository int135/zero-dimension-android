package com.example.write.world

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Actual chat controller and application repository; no device data, network or model. */
class WorldOnePageTest {
    private val actor = WorldRole("甲", "画图", "a")
    private val entries = linkedMapOf("a" to World("a", "同名", places = listOf(WorldPresets.main), roles = listOf(actor)),
        "b" to World("b", "同名", places = listOf(WorldPresets.main), roles = listOf(actor.copy(id = "b"))))
    private var active = "a"
    private val store = object : WorldStore {
        override suspend fun read() = WorldBook(entries.values.toList(), active)
        override suspend fun select(id: String) { active = id }
        override fun commit(before: World, after: World) {
            check(active == before.id && entries[active] == before); entries[active] = after
        }
    }
    private var calls = 0
    private val started = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()
    private val repo = WorldRepository(store) { object : WorldModel {
        override val online = false
        override suspend fun complete(request: WorldRequest): String {
            calls++; started.complete(Unit); release.await(); return """{"replies":[{"name":"甲","text":"画好了。"}]}"""
        }
    } }
    private suspend fun WorldController.done() = withTimeout(5000) {
        while (busy) delay(5)
        assertNull(error)
    }

    @Test fun noRoomUntilSelectionSwitchBackRestoresExactThreadAndDraft() = runBlocking {
        val drafts = WorldDrafts()
        val ui = WorldController(this, drafts, repo)
        ui.load(); ui.done()
        assertEquals(WorldAddress(), ui.address)
        ui.select("a"); ui.done()
        assertEquals(WorldAddress("a"), ui.address)
        ui.createPlace(ui.book.active!!, "工房", listOf("a")); ui.done()
        assertEquals(WorldAddress("a", "工房"), ui.address)
        assertEquals(1, ui.book.active!!.visits.size)
        val fallback = ui.book.active!!
        drafts[fallback] = WorldDraft("暂存")
        ui.send(fallback); ui.done()
        assertEquals(0, calls)
        ui.conversation(fallback, fallback.activeConversationId!!); ui.done()
        val first = ui.book.active!!
        drafts[first] = WorldDraft("给第一间的消息")
        ui.createConversation(first, "试做", listOf("a")); ui.done()
        val second = ui.book.active!!
        drafts[second] = WorldDraft("给新会话的消息")
        ui.select("b"); ui.done()
        assertEquals(WorldAddress("b"), ui.address)
        assertEquals(WorldDraft(), drafts[ui.book.active!!])
        ui.send(second); ui.done(); assertEquals(0, calls)
        ui.select("a"); ui.done()
        assertEquals(second.activeConversationId, ui.address.chat)
        assertEquals("给新会话的消息", drafts[ui.book.active!!].text)
        ui.conversation(ui.book.active!!, first.activeConversationId!!); ui.done()
        assertEquals("给第一间的消息", drafts[ui.book.active!!].text)
        val returned = WorldController(this, drafts, repo)
        returned.load(); returned.done()
        assertEquals(ui.address, returned.address)
        assertEquals(0, calls)
    }

    @Test fun coldStartRestoresLastNewConversationInCorrectCopyWithoutAdvancingTimeline() = runBlocking {
        var persisted: WorldAddress? = null
        val prefs = object : WorldResume {
            override fun read() = persisted
            override fun write(value: WorldAddress) { persisted = value }
        }
        val first = WorldController(this, WorldDrafts(), repo, prefs)
        first.load(); first.done(); first.select("b"); first.done()
        first.createPlace(first.book.active!!, "工房", emptyList()); first.done()
        first.createConversation(first.book.active!!, "夜班", emptyList()); first.done()
        val last = first.address
        first.createPlace(first.book.active!!, "另一个房间", emptyList()); first.done()
        assertNull(first.address.chat)
        val tick = entries["b"]!!.tick
        active = "a" // A different shared selection outranks the old scene preference.
        val changed = WorldController(this, WorldDrafts(), repo, prefs)
        changed.load(); changed.done()
        assertEquals("a", changed.book.activeId)
        assertNotEquals("b", changed.address.copy)
        active = "b"
        val cold = WorldController(this, WorldDrafts(), repo, prefs)
        cold.load(); cold.done()
        assertEquals(last, cold.address)
        assertEquals("夜班", cold.book.active!!.activeConversation!!.name)
        assertEquals(tick, cold.book.active!!.tick); assertEquals(0, calls)
    }

    @Test fun legacyFallbackUsesRealChatAndDeletedStableIdCannotSelectDifferentRoom() {
        val locations = WorldLocations()
        val world = entries.getValue("a")
        assertEquals(WorldAddress(), locations.legacy(WorldBook(listOf(world), world.id)))
        val old = world.copy(selectedConversations = mapOf(world.place to world.activeConversationId!!))
        val book = WorldBook(listOf(old), old.id)
        assertEquals(WorldAddress(old.id, old.place, old.activeConversationId), locations.legacy(book))
        assertEquals(WorldAddress(old.id, old.place), locations.valid(book, WorldAddress(old.id, old.place, "gone")))
        assertEquals(WorldAddress(), locations.valid(book, WorldAddress("other", old.place, old.activeConversationId)))
    }

    @Test fun onePanelBackRestoresParentAndNeverSwitchesTheChatOrItsDraft() = runBlocking {
        val drafts = WorldDrafts()
        val ui = WorldController(this, drafts, repo)
        ui.load(); ui.done(); ui.select("a"); ui.done()
        ui.enter(ui.book.active!!, WorldPresets.main); ui.done()
        ui.conversation(ui.book.active!!, ui.book.active!!.activeConversationId!!); ui.done()
        val world = ui.book.active!!
        val address = ui.address
        drafts[world] = WorldDraft("未发的内容")
        ui.open(WorldPanel.ACTIONS)
        ui.advancePanel(WorldPanel.INVITE)
        ui.advancePanel(WorldPanel.ROLES)
        ui.backPanel()
        assertEquals(WorldPanel.INVITE, ui.panel)
        ui.backPanel()
        assertEquals(WorldPanel.ACTIONS, ui.panel)
        ui.backPanel()
        assertNull(ui.panel)
        assertEquals(address, ui.address)
        assertEquals("未发的内容", drafts[world].text)
        assertEquals(0, calls)
    }

    @Test fun splitFieldsStayInTheSelectedSessionAndRewindRestoresTheActualMode() = runBlocking {
        val drafts = WorldDrafts()
        val ui = WorldController(this, drafts, repo)
        ui.load(); ui.done(); ui.select("a"); ui.done()
        ui.enter(ui.book.active!!, WorldPresets.main); ui.done()
        ui.conversation(ui.book.active!!, ui.book.active!!.activeConversationId!!); ui.done()
        val world = ui.book.active!!
        val typed = WorldDraft(text = "下一步怎么做", sceneMode = true, scene = "门外脚步响了")
        drafts[world] = typed
        ui.createConversation(world, "别的会话", listOf("a")); ui.done()
        assertEquals(WorldDraft(), drafts[ui.book.active!!])
        ui.conversation(ui.book.active!!, world.activeConversationId!!); ui.done()
        assertEquals(typed, drafts[ui.book.active!!])
        release.complete(Unit)
        ui.send(ui.book.active!!); ui.done()
        val saved = ui.book.active!!.localTurns.single()
        assertEquals(typed.input, saved.splitInput)
        assertEquals(WorldDraft(), drafts[ui.book.active!!])
        ui.rewind(ui.book.active!!, saved); ui.done()
        assertEquals(typed, drafts[ui.book.active!!])
        // 在「我说」里发送也应携带已写的场景，两项只产生一轮。
        drafts[ui.book.active!!] = typed.copy(sceneMode = false)
        ui.send(ui.book.active!!); ui.done()
        val combined = ui.book.active!!.localTurns.single()
        assertEquals(typed.input, combined.splitInput)
        assertEquals(typed.message(), combined.userText)
        assertEquals(WorldDraft(), drafts[ui.book.active!!])
        drafts[ui.book.active!!] = WorldDraft(sceneMode = true, scene = "雨停了")
        ui.send(ui.book.active!!); ui.done()
        assertEquals(WorldInput(scene = "雨停了"), ui.book.active!!.localTurns.last().splitInput)
        assertEquals(WorldPresets.main, ui.book.active!!.place)
        assertEquals(3, calls)
    }

    @Test fun stopDuringReplyBlocksSwitchAndPreservesUnsentText() = runBlocking {
        val drafts = WorldDrafts()
        val ui = WorldController(this, drafts, repo)
        ui.load(); ui.done(); ui.select("a"); ui.done()
        ui.enter(ui.book.active!!, WorldPresets.main); ui.done()
        val candidate = ui.book.active!!
        ui.conversation(candidate, candidate.activeConversationId!!); ui.done()
        val world = ui.book.active!!
        drafts[world] = WorldDraft("留着这段")
        ui.send(world); withTimeout(5000) { started.await() }; ui.select("b")
        assertEquals("a", ui.address.copy)
        ui.stop(); ui.done(); assertEquals("留着这段", drafts[world].text)
        assertTrue(ui.book.active!!.turns.isEmpty())
        release.complete(Unit)
        ui.send(world); ui.done()
        assertEquals("画好了。", ui.book.active!!.localTurns.single().replies.single().text)
        assertEquals(WorldDraft(), drafts[ui.book.active!!])
        assertEquals(2, calls)
    }
}
