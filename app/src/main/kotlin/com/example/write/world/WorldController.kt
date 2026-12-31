package com.example.write.world

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.state.StateSchema
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class WorldDraft(
    val text: String = "",
    val targetId: String? = null,
    val sceneMode: Boolean = false,
    val scene: String = "",
) {
    // 当前编辑项不决定发送范围。只写对白时沿用普通消息的点名逻辑。
    val input get() = WorldInput(scene, text.ifBlank { "" })
    val hasText get() = input.hasText
    val length get() = text.length + scene.length
    fun message() = if (scene.isNotBlank()) input.message() else text
}

internal fun WorldTurn.rewindDraft(): WorldDraft? = splitInput?.let {
    WorldDraft(text = it.dialogue, sceneMode = it.scene.isNotBlank(), scene = it.scene)
} ?: userText.takeIf { it.isNotBlank() }?.let { WorldDraft(it) }

// Key by stable conversation ID, never by its mutable name. Keep manuscripts out of Activity state.
internal class WorldDrafts : ViewModel() {
    private val values = mutableStateMapOf<Pair<String, String>, WorldDraft>()
    val location = WorldLocations()
    private val reading = mutableMapOf<Pair<String, String>, Pair<Int, Int>>()

    fun viewport(world: World): Pair<Int, Int>? =
        world.activeConversationId?.let { reading[world.id to it] }

    fun viewport(world: World, index: Int, offset: Int) {
        world.activeConversationId?.let { reading[world.id to it] = index to offset }
    }

    operator fun get(world: World): WorldDraft {
        val conversationId = world.activeConversationId ?: return WorldDraft()
        val draft = values[world.id to conversationId] ?: return WorldDraft()
        return if (draft.targetId == null || world.present.any { it.id == draft.targetId }) draft
        else draft.copy(targetId = null)
    }

    operator fun set(world: World, draft: WorldDraft) {
        val conversationId = world.activeConversationId ?: return
        val key = world.id to conversationId
        if (draft == WorldDraft()) values.remove(key) else values[key] = draft
    }

    fun prune(book: WorldBook) {
        val ids = book.worlds.map { it.id }.toSet()
        val current = book.active
        val activeConversations = current?.conversations?.map { it.id }?.toSet().orEmpty()
        fun invalid(key: Pair<String, String>): Boolean {
            val (copy, chat) = key
            return copy !in ids || (current?.id == copy && chat !in activeConversations)
        }
        reading.keys.removeAll(::invalid)
        values.keys.toList().forEach { key ->
            val (copyId, conversationId) = key
            when {
                invalid(key) ->
                    values.remove(key)
                current != null && copyId == current.id -> {
                    val draft = values[key]
                    if (draft?.targetId != null && current.presentIn(conversationId).none { it.id == draft.targetId }) {
                        values[key] = draft.copy(targetId = null)
                    }
                }
            }
        }
    }
}

// A quote is not automatically shared, cropped or committed.
internal fun progressDraft(notes: String, quote: String): String =
    listOf(notes, quote).filter { it.isNotBlank() }.joinToString("\n")

// Selection is explicit. A fallback "主线 / 会话 1" in the legacy data model does not
// mean the user has chosen that destination. Keep only stable IDs, scoped to the copy.
internal data class WorldAddress(val copy: String? = null, val place: String? = null, val chat: String? = null)

/** Only navigation identifiers, never text, model output, people or settings. */
internal interface WorldResume {
    fun read(): WorldAddress?
    fun readFor(copy: String): WorldAddress? = read()?.takeIf { it.copy == copy }
    fun write(value: WorldAddress)

    companion object {
        fun onDevice(app: Context): WorldResume {
            val prefs = app.getSharedPreferences("world-chat-last-location", Context.MODE_PRIVATE)
            return object : WorldResume {
                override fun read(): WorldAddress? {
                    val copy = prefs.getString("copy", null) ?: return null
                    return WorldAddress(copy, prefs.getString("place", null), prefs.getString("chat", null))
                }

                override fun readFor(copy: String): WorldAddress? {
                    val chat = prefs.getString("chat:" + copy, null) ?: return super.readFor(copy)
                    return WorldAddress(copy, prefs.getString("place:" + copy, null), chat)
                }

                override fun write(value: WorldAddress) {
                    if (value.copy == null) return
                    prefs.edit().putString("copy", value.copy).putString("place", value.place)
                        .putString("chat", value.chat).putString("place:" + value.copy, value.place)
                        .putString("chat:" + value.copy, value.chat).apply()
                }
            }
        }
    }
}

internal class WorldLocations {
    private var lastCopy: String? = null
    private val places = mutableMapOf<String, String>()
    private val chats = mutableMapOf<Pair<String, String>, String>()

    fun remember(value: WorldAddress) {
        lastCopy = value.copy
        val id = value.copy ?: return
        val place = value.place ?: return
        places[id] = place
        value.chat?.let { chats[id to place] = it }
    }

    fun current(book: WorldBook): WorldAddress {
        val world = book.active?.takeIf { it.id == lastCopy } ?: return WorldAddress()
        return inCopy(world)
    }

    // The old UI saved the current copy and location; reuse a selection or a real conversation
    // there, not a synthetic default that would open an unrelated empty chat.
    fun legacy(book: WorldBook): WorldAddress {
        val world = book.active ?: return WorldAddress()
        val chat = world.activeConversationId ?: return WorldAddress()
        val confirmed = world.selectedConversations[world.place] == chat ||
            world.turns.any { it.conversationId == chat && it.place == world.place }
        return if (confirmed) WorldAddress(world.id, world.place, chat) else WorldAddress()
    }

    fun inCopy(world: World): WorldAddress {
        val place = places[world.id] ?: world.place.takeIf {
            world.selectedConversations.containsKey(it) || world.visits.isNotEmpty() || world.turns.any { t -> t.place == it }
        }
        return if (place != null && place == world.place && place in world.places) inPlace(world)
            else WorldAddress(world.id)
    }

    fun inPlace(world: World): WorldAddress {
        val chosen = chats[world.id to world.place] ?: world.selectedConversations[world.place]
        return WorldAddress(world.id, world.place, chosen?.takeIf { it == world.activeConversationId })
    }

    fun valid(book: WorldBook, address: WorldAddress): WorldAddress {
        val world = book.active?.takeIf { it.id == address.copy } ?: return WorldAddress()
        return when {
            address.place == null || address.place != world.place || address.place !in world.places -> WorldAddress(world.id)
            address.chat == null || address.chat != world.activeConversationId -> WorldAddress(world.id, world.place)
            else -> address
        }
    }
}

internal enum class WorldPanel {
    COPIES, PLACES, CHATS, ACTIONS, NEW_PLACE, NEW_CHAT, EDIT_CHAT, RENAME_CHAT, NOTES, INVITE, TARGET, REWIND,
    ROLES, EDIT_ROLE, DELETE_ROLE, DELETE_CHAT, DELETE_PLACE, INHERITED_MEMORY, RECALL_LINE,
}

// One slot on screen; this stack contains only Back targets, never visible windows.
internal data class PickerTarget(val world: World, val place: String, val chatId: String? = null) {
    val conversation get() = world.conversations.singleOrNull { it.id == chatId && it.place == place }
}

internal data class WorldPane(val screen: WorldPanel, val parent: WorldPane? = null, val target: PickerTarget? = null) {
    fun child(screen: WorldPanel, target: PickerTarget? = this.target) = WorldPane(screen, this, target)
}

internal interface WorldRoleEditor {
    suspend fun save(world: World, role: WorldRole?, name: String, persona: String)
    suspend fun delete(world: World, role: WorldRole)
}

internal class WorldController(
    private val scope: CoroutineScope,
    val drafts: WorldDrafts,
    private val repository: WorldRepository,
    private val resume: WorldResume? = null,
    private val roleEditor: WorldRoleEditor? = null,
) {
    fun refreshSynopsis(copy:String,text:String) {
        val active=book.active ?: return
        if(!busy && address.copy==copy && active.id==copy && active.mainline!=text)
            book=book.copy(worlds=book.worlds.map { if(it.id==copy) it.copy(mainline=text) else it })
    }
    // Refresh only the historical derived summary metadata after a global clear.
    // Keep locally painted conversation location, selection, raw turns and drafts intact.
    fun refreshPlotReferences(copy:String,persisted:World?) {
        if(busy || address.copy!=copy || persisted==null) return
        val references=persisted.turns.associateBy { it.id }
        book=book.copy(worlds=book.worlds.map { world ->
            if(world.id!=copy)world else world.copy(turns=world.turns.map { turn->
                references[turn.id]?.let { turn.copy(plotReference=it.plotReference, sessionReference=it.sessionReference) } ?: turn
            })
        })
    }
    var book by mutableStateOf(WorldBook())
        private set
    var address by mutableStateOf(WorldAddress())
        private set
    var pane by mutableStateOf<WorldPane?>(null)
        private set
    val panel: WorldPanel? get() = pane?.screen
    val canEditRoles: Boolean get() = roleEditor != null
    var editedRole by mutableStateOf<WorldRole?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    val pendingStates get() = repository.pendingStates
    var sending by mutableStateOf(false)
        private set
    var continuing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var quotedProgress by mutableStateOf("")
        private set
    var rewindChoice by mutableStateOf<WorldTurn?>(null)
        private set
    var recallTarget by mutableStateOf<Pair<World, WorldLine>?>(null)
        private set
    private var operation: Job? = null

    fun open(next: WorldPanel? = null) {
        if (busy) return
        changePane(next?.let { WorldPane(it) })
    }

    fun advancePanel(next: WorldPanel) {
        if (!busy) changePane(pane?.child(next) ?: WorldPane(next))
    }

    fun backPanel() {
        if (!busy) changePane(pane?.parent)
    }

    private fun changePane(new: WorldPane?) {
        pane = new
        error = null
        if (panel != WorldPanel.NOTES) quotedProgress = ""
        if (panel != WorldPanel.REWIND) rewindChoice = null
        if (panel != WorldPanel.RECALL_LINE) recallTarget = null
        if (panel != WorldPanel.EDIT_ROLE && panel != WorldPanel.DELETE_ROLE) editedRole = null
    }

    fun quote(place: String, name: String, text: String) {
        if (busy) return
        open(WorldPanel.NOTES)
        quotedProgress = "【$place】$name：$text"
    }

    private fun update(result: WorldBook, next: WorldAddress = address, keep: WorldPane? = null) {
        drafts.prune(result)
        book = result
        address = drafts.location.valid(result, next)
        changePane(keep?.takeIf { address.copy != null && address.copy == next.copy })
        drafts.location.remember(address)
        if (address.chat != null) resume?.write(address)
    }

    fun load() = runAction {
        var result = repository.load()
        val saved = result.activeId?.let { resume?.readFor(it) }
        if (saved != null && saved.copy == result.activeId) {
            val world = result.active
            if (world != null && saved.place != null && saved.chat != null &&
                (world.place != saved.place || world.activeConversationId != saved.chat)) {
                result = repository.restoreLocation(world.id, saved.place, saved.chat)
            }
            val found = drafts.location.valid(result, saved)
            // Deleted/replaced children must never silently switch to a different copy or thread.
            update(result, found)
        } else {
            val recent = drafts.location.current(result)
            val active = result.active
            update(result, if (recent.copy != null) recent else if (result.explicitlySelected && active != null)
                drafts.location.inCopy(active) else drafts.location.legacy(result))
        }
    }

    fun refreshCast() = runAction { update(repository.load()) }

    var selectingCopy by mutableStateOf(false); private set

    fun select(id: String) = runAction {
        selectingCopy = true
        try {
            val result = repository.select(id)
            update(result, result.active?.let(drafts.location::inCopy) ?: WorldAddress())
        } finally { selectingCopy = false }
    }

    fun enter(world: World, place: String) = runAction {
        val result = repository.move(world.id, place)
        update(result, result.active?.let(drafts.location::inPlace) ?: WorldAddress())
    }

    fun createPlace(world: World, name: String, ids: List<String>) = runAction {
        val result = repository.createPlace(world.id, name, ids, enter = true)
        update(result, WorldAddress(world.id, name.trim()))
    }

    fun conversation(world: World, id: String) = runAction {
        update(repository.selectConversation(world.id, id), WorldAddress(world.id, world.place, id))
    }

    fun createConversation(world: World, name: String, ids: List<String>) = runAction {
        val result = repository.createConversation(world.id, name, ids)
        update(result, WorldAddress(world.id, world.place, result.active?.activeConversationId))
    }

    fun editConversation(world: World, session: WorldConversation) {
        if (busy || panel != WorldPanel.CHATS || book.active != world || address.copy != world.id ||
            address.place != session.place || world.place != session.place || session !in world.conversations) return
        changePane(pane?.child(WorldPanel.EDIT_CHAT, PickerTarget(world, session.place, session.id)))
    }

    fun choosePlaceDeletion(world: World, place: String) {
        if (busy || panel != WorldPanel.PLACES || book.active != world || address.copy != world.id ||
            place !in world.places) return
        changePane(pane?.child(WorldPanel.DELETE_PLACE, PickerTarget(world, place)))
    }

    fun editRole(role: WorldRole?) {
        if (!canEditRoles || busy || panel != WorldPanel.ROLES) return
        advancePanel(WorldPanel.EDIT_ROLE)
        editedRole = role
    }

    fun saveRole(world: World, name: String, persona: String) = runAction {
        val editor = roleEditor ?: return@runAction
        if (address.copy != world.id || panel != WorldPanel.EDIT_ROLE) return@runAction
        val roles = pane?.parent
        editor.save(world, editedRole, name, persona)
        update(repository.load(), keep = roles)
    }

    fun deleteRole(world: World, role: WorldRole) = runAction {
        val editor = roleEditor ?: return@runAction
        if (address.copy != world.id || panel != WorldPanel.DELETE_ROLE || editedRole?.id != role.id) return@runAction
        val roles = pane?.parent?.parent
        editor.delete(world, role)
        update(repository.load(), keep = roles)
    }

    // Rows can refer to an inactive place or conversation. Never navigate to the row just to edit it.
    private fun rowAction(screen: WorldPanel, action: suspend (PickerTarget, WorldPane) -> Unit) = runAction {
        val opened = pane?.takeIf { it.screen == screen } ?: return@runAction
        val target = opened.target ?: return@runAction
        val list = generateSequence(opened.parent) { it.parent }.firstOrNull {
            it.screen == if (screen == WorldPanel.DELETE_PLACE) WorldPanel.PLACES else WorldPanel.CHATS
        } ?: return@runAction
        try {
            if (address.copy != target.world.id || book.active != target.world ||
                (target.chatId != null && address.place != target.place))
                throw ApiError(409, "列表已变化，请重新选择。")
            action(target, list)
        } catch (e: ApiError) {
            if (e.status == 409 || e.status == 404) update(repository.load())
            throw e
        }
    }

    fun renameConversation(name: String) = rowAction(WorldPanel.RENAME_CHAT) { target, list ->
        val id = target.conversation?.id ?: return@rowAction
        update(repository.renameConversation(target.world.id, id, name, expected = target.world), keep = list)
    }

    fun deleteConversation() = rowAction(WorldPanel.DELETE_CHAT) { target, list ->
        val id = target.conversation?.id ?: return@rowAction
        val result = repository.deleteConversation(target.world.id, id, expected = target.world)
        val next = if (address.chat == id) WorldAddress(target.world.id, target.place) else address
        if (next != address) resume?.write(next)
        update(result, next, keep = list)
    }

    fun deletePlace() = rowAction(WorldPanel.DELETE_PLACE) { target, list ->
        val result = repository.deletePlace(target.world.id, target.place, expected = target.world)
        val next = if (address.place == target.place) WorldAddress(target.world.id) else address
        if (next != address) resume?.write(next)
        update(result, next, keep = list)
    }

    fun setCast(world: World, ids: List<String>) = runAction {
        if (!ownsComposer(world) || panel != WorldPanel.INVITE) return@runAction
        try {
            update(repository.setCast(world.id, world.place, ids, expected = world))
        } catch (conflict: ApiError) {
            // Don't let an old sheet overwrite a cast from another session, or re-add a deleted role.
            if (conflict.status == 409) update(repository.load())
            throw conflict
        }
    }

    fun notes(world: World, goal: String, notes: String) = runAction {
        update(repository.updateProgress(world.id, goal, notes))
    }

    fun chooseRecall(world: World, turn: WorldTurn, role: String?) {
        if (busy || !ownsComposer(world) || turn !in world.localTurns) return
        open(WorldPanel.RECALL_LINE)
        recallTarget = world to turn.line(world.id, role)
    }

    fun recallLine() = runAction {
        val (expected, line) = recallTarget ?: return@runAction
        if (address.copy != line.copy || address.place != line.place || address.chat != line.chat)
            throw ApiError(409, "当前会话已更改。")
        update(repository.recallLine(expected, line))
    }

    fun chooseRewind(turn: WorldTurn) {
        if (busy) return
        open(WorldPanel.REWIND)
        rewindChoice = turn
    }

    fun rewind(world: World, turn: WorldTurn) = runAction {
        val result = repository.rewind(world.id, turn.id, expected = world)
        turn.rewindDraft()?.let { drafts[world] = it }
        update(result)
    }

    private fun ownsComposer(world: World) = address.copy == world.id && address.place == world.place &&
        address.chat != null && address.chat == world.activeConversationId && book.active == world

    fun continueConversation(world: World) {
        if (!ownsComposer(world)) return
        if (world.localTurns.isEmpty() || world.present.isEmpty()) return
        val target = world.present.find { it.id == drafts[world].targetId }?.name
        runAction(generating = true, continuingReply = true) {
            update(repository.continueConversation(world.id, target, expected = world))
        }
    }

    fun saveRoleFields(world: World, schema: StateSchema, onSaved: () -> Unit) {
        if (ownsComposer(world)) runAction {
            update(repository.saveRoleFields(world, schema))
            onSaved()
        }
    }

    fun toggleMemory(world: World) {
        if (ownsComposer(world)) runAction { update(repository.toggleMemory(world)) }
    }

    fun send(world: World) {
        if (!ownsComposer(world)) return
        val draft = drafts[world]
        if (!draft.hasText || world.present.isEmpty()) return
        val target = world.present.find { it.id == draft.targetId }?.name
        runAction(generating = true) {
            val result = if (draft.scene.isNotBlank()) repository.sendSplit(world.id, draft.input, target, expected = world)
                else repository.send(world.id, draft.text, target, expected = world)
            drafts[world] = WorldDraft()
            update(result)
        }
    }

    fun stop() {
        if (sending) operation?.cancel()
    }

    private fun runAction(generating: Boolean = false, continuingReply: Boolean = false, task: suspend () -> Unit) {
        if (busy) return
        busy = true
        sending = generating
        continuing = continuingReply
        error = null
        operation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                task()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = (failure as? ApiError)?.message ?: "操作未完成，请重试。"
            } finally {
                sending = false
                continuing = false
                busy = false
            }
        }
    }
}
