package com.example.write.world

import android.content.Context
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.feature.ai.CreativeStore
import com.example.ourworld.feature.ai.generateStateJson
import com.example.ourworld.feature.ai.state.StateSchema
import com.example.ourworld.feature.ai.state.StateScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.UUID

internal interface WorldStore {
    suspend fun read(): WorldBook
    suspend fun syncPlot(copy: String) {}
    fun plotTurnCommitted(copy: String) {}
    suspend fun select(id: String)
    fun contactHistory(copy: String, roles: List<String>): List<com.example.write.contacts.ContactExchange> = emptyList()
    fun sessionOverview(world: World): String = ""
    fun stageStates(before: World, turnId: String, states: Map<String, String>): Map<String, String> = states
    fun discardStates(turnId: String) {}
    /** Compare the snapshot, including the cast, with current data in the same transaction. */
    fun commit(before: World, after: World)
    fun recall(before: World, after: World, line: WorldLine) = commit(before, after)
}

internal interface WorldModel {
    val online: Boolean
    suspend fun complete(request: WorldRequest): String
}

internal class ConfiguredModel(private val client: LocalModelClient) : WorldModel {
    override val online = client.online

    override suspend fun complete(request: WorldRequest): String {
        if (client.hint() == null) throw ApiError(400, "请先在 AI 配置中导入本机模型或启用 API。")
        request.generation?.let { return client.generateStateJson(it) }
        val result = StringBuilder()
        var reason = ""
        // LiteGenerator's JSON constraint is specifically the novel stateChanges schema.
        // Ask LiteRT for ordinary text and validate the same replies protocol on both routes.
        client.reply(request.messages, maxOutputTokens = if (online) 1500 else 850, jsonOutput = online,
            onFinishReason = { reason = it }).collect {
            if (result.length + it.length > 12000) throw ApiError(422, "回复过长，本轮未保存。")
            result.append(it)
        }
        return request.completedReply(result.toString(), reason)
    }
}

internal class WorldRepository(
    private val store: WorldStore,
    private val model: () -> WorldModel,
) {
    constructor(context: Context) : this(WorldDatabase(CreativeStore.get(context)),
        { ConfiguredModel(LocalModelClient(context.applicationContext)) })

    suspend fun load() = run { store.read() }

    suspend fun select(id: String) = run {
        if (store.read().worlds.none { it.id == id }) throw ApiError(404, "副本已不存在。")
        store.select(id)
        store.read()
    }

    suspend fun edit(id: String, goal: String, places: List<String>) = update(id) { world ->
        val names = places.map { it.trim() }
        world.copy(goal = goal.trim(), places = names, place = world.place.ifEmpty { names.firstOrNull().orEmpty() }, casts = world.casts.filterKeys { it in names },
            selectedConversations = world.selectedConversations.filterKeys { it in names })
    }

    suspend fun createPlace(id: String, name: String, roleIds: List<String> = emptyList(), enter: Boolean = false) = update(id) { world ->
        val place = name.trim()
        require(place.isNotBlank() && world.places.none { it.equals(place, ignoreCase = true) }) {
            "请输入不重复的场景名称。"
        }
        world.checkRoles(roleIds)
        // A recreated location has a new conversation ID, never the erased legacy ID.
        val base = world.withSavedConversations()
        val first = WorldConversation(UUID.randomUUID().toString(), place, "会话 1", roleIds.distinct(), world.tick)
        val added = base.copy(places = base.places + place, casts = base.casts + (place to roleIds.distinct()),
            savedConversations = base.savedConversations + first)
        if (enter) added.visit(place, world.time) else added.copy(place = world.place.ifEmpty { place })
    }

    suspend fun createConversation(id: String, name: String, roleIds: List<String>? = null) = update(id) { world ->
        if (world.place !in world.places) throw ApiError(409, "请先选择或新建场景。")
        val active = world.activeConversation
        val actors = roleIds ?: world.present.map { it.id }
        world.checkRoles(actors)
        val session = WorldConversation(UUID.randomUUID().toString(), world.place,
            conversationName(name), actors.distinct(), world.tick)
        (active?.let { world.saveConversation(it) } ?: world).saveConversation(session).copy(
            selectedConversations = world.selectedConversations + (world.place to session.id),
        )
    }

    suspend fun selectConversation(id: String, conversationId: String) = update(id) { world ->
        val session = world.localConversation(conversationId)
        world.copy(selectedConversations = world.selectedConversations + (world.place to session.id))
    }

    // UI restore is not a narrative visit; it must not advance time or create a witness event.
    suspend fun restoreLocation(id: String, place: String, chat: String) = update(id) { world ->
        if (place !in world.places || world.conversations.none { it.place == place && it.id == chat }) world
        else world.copy(place = place, selectedConversations = world.selectedConversations + (place to chat))
    }

    suspend fun renameConversation(id: String, conversationId: String, name: String, expected: World? = null) = update(id) { world ->
        world.checkExpected(expected)
        world.saveConversation(world.localConversation(conversationId).copy(name = conversationName(name)))
    }

    suspend fun deleteConversation(id: String, conversationId: String, expected: World? = null) =
        update(id, reloadAfterCommit = true) { world ->
            world.checkExpected(expected)
            val target = world.localConversation(conversationId)
            val explicit = world.withSavedConversations()
            explicit.copy(
                savedConversations = explicit.savedConversations.filterNot { it.id == target.id },
                selectedConversations = explicit.selectedConversations.filterValues { it != target.id },
                turns = explicit.turns.filterNot { it.conversationId == target.id && it.place == target.place },
            ).refreshMemories()
        }

    suspend fun deletePlace(id: String, place: String, expected: World? = null) =
        update(id, reloadAfterCommit = true) { world ->
            world.checkExpected(expected)
            if (place !in world.places) throw ApiError(404, "这个场景已不存在。")
            val explicit = world.withSavedConversations()
            explicit.copy(
                places = explicit.places.filterNot { it == place },
                place = if (explicit.place == place) explicit.places.firstOrNull { it != place }.orEmpty() else explicit.place,
                savedConversations = explicit.savedConversations.filterNot { it.place == place },
                selectedConversations = explicit.selectedConversations - place,
                turns = explicit.turns.filterNot { it.place == place },
                visits = explicit.visits.filterNot { it.place == place },
                casts = explicit.casts - place,
            ).refreshMemories()
        }

    suspend fun setCast(id: String, place: String, roleIds: List<String>, expected: World? = null) = update(id) { world ->
        world.checkExpected(expected)
        require(place == world.place) { "场景已更改，请重新选择。" }
        world.checkRoles(roleIds)
        val session = world.activeConversation ?: throw ApiError(409, "请先选择会话。")
        world.saveConversation(session.copy(roleIds = roleIds.distinct()))
    }

    private fun conversationName(name: String): String = name.trim().also { title ->
        require(title.length in 1..40 && title.none { it.isISOControl() }) { "会话名称需为 1–40 字。" }
    }

    private fun World.checkRoles(ids: List<String>) {
        require(ids.all { key -> roles.any { it.id == key } }) { "角色已更改，请重新选择。" }
    }

    private fun World.localConversation(id: String) = conversations.find { it.place == place && it.id == id }
        ?: throw ApiError(404, "当前场景没有这个会话。")

    private fun World.saveConversation(session: WorldConversation) = copy(
        savedConversations = if (savedConversations.any { it.id == session.id }) {
            savedConversations.map { if (it.id == session.id) session else it }
        } else savedConversations + session,
    )

    suspend fun updateNotes(id: String, notes: String) = update(id) { it.copy(notes = notes) }

    suspend fun updateProgress(id: String, goal: String, notes: String) = update(id) {
        it.copy(goal = goal.trim(), notes = notes)
    }

    suspend fun move(id: String, place: String) = update(id) { world ->
        require(place in world.places) { "请选择这个副本中的地点。" }
        if (place == world.place) world else world.visit(place, world.time)
    }

    suspend fun advance(id: String, time: String = "") = update(id) { world ->
        if (world.place !in world.places) throw ApiError(409, "请先选择或新建场景。")
        world.visit(world.place, time.trim().ifEmpty { world.time })
    }

    private fun World.visit(destination: String, label: String): World {
        val event = WorldVisit(tick + 1, destination, label, presentAt(destination).map { it.id })
        return copy(place = destination, tick = event.tick, time = label, visits = visits + event)
    }

    suspend fun saveRoleFields(expected: World, next: StateSchema) = update(expected.id) { world ->
        world.checkExpected(expected.copy(mainline = world.mainline))
        val session = world.activeConversation ?: throw ApiError(409, "请先选择会话。")
        if (!world.memoryEnabled) throw ApiError(409, "请先开启角色记忆。")
        if (!next.isValid() || next.fields.any { it.scope != StateScope.Role || it.locked })
            throw ApiError(422, "请检查状态路径、重复字段或父子路径冲突。")
        val previous = world.roleSchema
        if (previous == next) return@update world
        world.saveConversation(session.copy(roleFields = next.encode())).copy(
            turns = world.turns.map { if (it.conversationId == session.id) it.remapRoleStates(previous, next) else it },
        )
    }

    // 开关仅属于当前会话。清掉各轮已保存的动态值，撤回时不会复活旧周期。
    suspend fun toggleMemory(expected: World) = update(expected.id) { world ->
        world.checkExpected(expected.copy(mainline = world.mainline))
        val session = world.activeConversation ?: throw ApiError(409, "请先选择会话。")
        world.saveConversation(session.copy(memoryCycle = session.memoryCycle + 1)).copy(
            turns = world.turns.map { turn ->
                if (turn.conversationId != session.id) turn else turn.withoutRoleState()
            },
        )
    }

    internal data class PendingStates(val id: String, val copy: String, val session: String, val values: Map<String,String>)
    val pendingStates = MutableStateFlow<PendingStates?>(null)

    suspend fun send(id: String, text: String, target: String? = null, expected: World? = null) = freshTurn(id,expected) { world, turnId ->
        world.generate(turnId, text, target, continuation = false)
    }

    suspend fun sendSplit(id: String, input: WorldInput, target: String? = null, expected: World? = null) = freshTurn(id,expected) { world, turnId ->
        world.generate(turnId, input.message(), target, continuation = false, splitInput = input)
    }

    suspend fun continueConversation(id: String, target: String? = null, expected: World? = null) = freshTurn(id,expected) { world, turnId ->
        world.generate(turnId, "", target, continuation = true)
    }

    private suspend fun freshTurn(id:String,expected:World?,generate:suspend (World,String)->World):WorldBook {
        store.syncPlot(id)
        val turnId = UUID.randomUUID().toString()
        var staged = false
        var saved = false
        try {
            return update(id) { world ->
                world.checkExpected(expected?.copy(mainline=world.mainline, playerRole=world.playerRole))
                staged = world.memoryEnabled
                generate(world, turnId)
            }.also { saved = true; store.plotTurnCommitted(id) }
        } finally {
            if (staged) {
                pendingStates.value?.takeIf { it.id == turnId }?.let { pendingStates.compareAndSet(it, null) }
                if (!saved) withContext(NonCancellable + Dispatchers.IO) { store.discardStates(turnId) }
            }
        }
    }

    suspend fun rewind(id: String, turnId: String, expected: World? = null) = update(id) { world ->
        world.checkExpected(expected)
        val selected = world.localTurns.find { it.id == turnId }
            ?: throw ApiError(404, "这条对话不在当前会话里。")
        world.copy(turns = world.turns.filterNot { it.conversationId == selected.conversationId && it.tick >= selected.tick })
            .refreshMemories()
    }

    suspend fun recallLine(expected: World, line: WorldLine): WorldBook = run {
        val before = store.read().active ?: throw ApiError(409, "当前副本已更改。")
        before.checkExpected(expected.copy(mainline = before.mainline))
        val after = before.withoutLine(line)
        currentCoroutineContext().ensureActive()
        store.recall(before, after, line)
        store.read() // Load version-valid plot summary and surviving time label, not the pre-delete UI snapshot.
    }

    private fun World.checkExpected(expected: World?) {
        if (expected != null && this != expected) throw ApiError(409, "会话或角色已更改，请重新打开后操作。")
    }

    private suspend fun World.generate(turnId: String, text: String, target: String?, continuation: Boolean, splitInput: WorldInput? = null): World {
        val session = activeConversation ?: throw ApiError(409, "请先选择会话。")
        val route = model()
        val speakers = validatedSpeakers(text, target, continuation, splitInput)
        val reference = sceneReference(store.sessionOverview(this))
        // Read back the entire cast before prose. No database lock spans either request.
        val states = if (memoryEnabled) {
            suspend fun ensureCurrent() {
                currentCoroutineContext().ensureActive()
                if (store.read().active != this) throw ApiError(409, "会话或角色已更改，请重新发送。")
            }
            val staged = generateRoleStates(route, text, continuation, splitInput, speakers.second, ::ensureCurrent, reference)
            ensureCurrent()
            val actual = store.stageStates(this, turnId, staged)
            if (actual != staged) throw ApiError(409, "角色状态未完整写入，本轮尚未生成正文。")
            pendingStates.value = PendingStates(turnId, id, session.id, actual)
            actual
        } else emptyMap()
        val request = request(text, target, route.online, continuation, splitInput, states, speakers, reference) {
            roles -> store.contactHistory(id, roles)
        }
        val replies = request.parse(route.complete(request))
        val turn = WorldTurn(turnId, place, text, replies,
            tick + 1, time, present.map { it.id }, session.id, splitInput, request.plotReference, states,
            session.memoryCycle, reference.session)
        return saveConversation(session).copy(tick = turn.tick, turns = turns + turn).refreshMemories()
    }

    // Never hold a SQLite transaction or a UI lock while waiting for the model. Failed,
    // cancelled and stale replies cannot leave half a turn or advance the clock.
    private suspend fun update(id: String, reloadAfterCommit: Boolean = false, change: suspend (World) -> World): WorldBook = run {
        val book = store.read()
        val before = book.active?.takeIf { it.id == id } ?: throw ApiError(409, "当前副本已更改，请重新打开。")
        val edited = change(before)
        if (edited == before) return@run book
        val after = edited.withSavedConversations()
        after.validate()
        currentCoroutineContext().ensureActive()
        store.commit(before, after)
        // Hard deletes retain the counter but derive time labels from surviving genuine events.
        if (reloadAfterCommit) store.read() else book.copy(worlds = book.worlds.map { if (it.id == id) after else it })
    }

    private suspend fun run(action: suspend () -> WorldBook): WorldBook = withContext(Dispatchers.IO) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw ApiError(400, e.message ?: "请检查输入。")
        } catch (_: Exception) {
            throw ApiError(500, "场景操作未完成，请检查本机存储或重试。")
        }
    }
}
