package com.example.write.world

import com.example.ourworld.feature.ai.PlayerRoleCard

data class WorldBook(val worlds: List<World> = emptyList(), val activeId: String? = null, val explicitlySelected: Boolean = false) {
    val active: World? get() = worlds.find { it.id == activeId }
}

private fun displayTime(tick: Long, time: String) =
    if (time.isBlank()) "第 $tick 刻" else "第 $tick 刻 · $time"

data class World(
    val id: String,
    val name: String,
    val goal: String = "",
    val places: List<String> = WorldPresets.places,
    val roles: List<WorldRole> = emptyList(),
    val place: String = places.firstOrNull().orEmpty(),
    val notes: String = "",
    val turns: List<WorldTurn> = emptyList(),
    val tick: Long = 0,
    val time: String = "",
    val visits: List<WorldVisit> = emptyList(),
    val casts: Map<String, List<String>> = emptyMap(),
    internal val savedConversations: List<WorldConversation> = emptyList(),
    internal val selectedConversations: Map<String, String> = emptyMap(),
    internal val mainline: String = "",
    internal val usesSavedConversations: Boolean = false,
    internal val playerRole: PlayerRoleCard = PlayerRoleCard(),
) {
    val conversations: List<WorldConversation> get() = places.flatMap { location ->
        savedConversations.filter { it.place == location }.ifEmpty {
            // Only a never-opened legacy world gets a virtual initial session. Persisted scenes
            // can legitimately have zero sessions; deletion never fabricates a replacement.
            if (usesSavedConversations) emptyList() else listOf(defaultConversation(location))
        }
    }
    private fun conversationAt(location: String) = conversations.filter { it.place == location }.let { entries ->
        entries.firstOrNull { it.id == selectedConversations[location] } ?: entries.firstOrNull()
    }
    internal fun withSavedConversations(): World = if (usesSavedConversations) this else
        copy(usesSavedConversations = true, savedConversations = conversations)
    val activeConversation: WorldConversation? get() = conversationAt(place)
    val memoryEnabled get() = activeConversation?.memoryCycle?.rem(2L) == 1L
    val activeConversationId: String? get() = activeConversation?.id
    fun presentIn(conversationId: String): List<WorldRole> {
        val session = conversations.find { it.id == conversationId } ?: return emptyList()
        val ids = session.roleIds ?: casts[session.place]
        return if (ids == null) {
            if (session.id == sceneDefaultId(WorldPresets.main) && session.place == WorldPresets.main) roles else emptyList()
        } else roles.filter { it.id in ids }
    }
    val present: List<WorldRole> get() = presentAt(place)
    fun presentAt(location: String): List<WorldRole> =
        conversationAt(location)?.let { presentIn(it.id) }.orEmpty()
    val localTurns get() = activeConversationId?.let { current ->
        turns.filter { it.conversationId == current }
    }.orEmpty()
    val timeline get() = displayTime(tick, time)
}

// Exactly the same persisted body goes to character previews and the model prompt.
internal fun World.inheritedOverviewForPrompt(): String = mainline

data class WorldConversation(
    val id: String,
    val place: String,
    val name: String,
    val roleIds: List<String>?,
    val createdTick: Long,
    val memoryCycle: Long = 0, // 奇数开启，偶数关闭。旧请求不能写入下一次开启的会话。
    internal val roleFields: String? = null, // null 跟随默认字段，空数组表示用户已移除所有字段。
)

internal fun sceneDefaultId(place: String) = "default:" + place
internal fun defaultConversation(place: String) =
    WorldConversation(sceneDefaultId(place), place, "会话 1", null, 0L)

data class WorldRole(
    val name: String,
    val persona: String,
    val id: String,
    val memories: List<WorldMemory> = emptyList(),
) {
    val memory get() = memories.joinToString("\n") { "第 ${it.tick} 刻 · ${it.place}：${it.text}" }
}

data class WorldMemory(val tick: Long, val place: String, val text: String)
/** Two authored inputs share a single turn. Store exactly what was typed, not a re-parsed display string. */
data class WorldInput(val scene: String = "", val dialogue: String = "") {
    val hasText: Boolean get() = scene.isNotBlank() || dialogue.isNotBlank()
    fun message(): String = buildList {
        if (scene.isNotBlank()) add("【场景与动作】\n$scene")
        if (dialogue.isNotBlank()) add("【我说】\n$dialogue")
    }.joinToString("\n\n")
}

data class WorldVisit(val tick: Long, val place: String, val time: String, val witnesses: List<String>)
data class WorldTurn(
    val id: String,
    val place: String,
    val userText: String,
    val replies: List<WorldReply>,
    val tick: Long,
    val time: String,
    val witnesses: List<String>,
    val conversationId: String = sceneDefaultId(place),
    val splitInput: WorldInput? = null,
    val plotReference:String? = null, // null = old turn without a recorded snapshot; empty = not used.
    val roleStates: Map<String, String> = emptyMap(),
    val memoryCycle: Long = 0, // 标明对话属于哪次开启，旧版本默认 0。
    val sessionReference: String = "",
) {
    val timeline get() = displayTime(tick, time)
    val isContinuation get() = userText.isEmpty()
}

// name is a historical display label. IDs, never mutable labels, own memories.
data class WorldReply(val name: String, val text: String, val roleId: String, val state: String = "", val materialPart: Int? = null)

object WorldPresets {
    const val main = "主线"
    val places: List<String> = emptyList()
}

internal fun String.excerpt(limit: Int): String {
    if (length <= limit) return this
    if (limit <= 1) return ""
    return take(limit - 1).dropLastWhile { it.isHighSurrogate() } + "…"
}

// Derived only from witnessed speech, not unverified model-generated summaries. Never replay
// role settings from an old room. The current cast, timeline and notes belong to the world.
internal fun World.refreshMemories(): World = copy(roles = roles.map { role ->
    val recent = turns.asReversed().asSequence().filter { role.id in it.witnesses }.take(12)
    role.copy(memories = recent.map { turn ->
        val mine = turn.replies.firstOrNull { it.roleId == role.id }
        val words = buildString {
            if (!turn.isContinuation) append("玩家：").append(turn.userText.excerpt(60))
            if (mine != null) append("；我：").append(mine.text.excerpt(100))
            else for (reply in turn.replies) append("；").append(reply.name).append("：").append(reply.text.excerpt(50))
        }
        WorldMemory(turn.tick, turn.place, words)
    }.toList())
})

internal fun World.validate() {
    require(goal.length <= 500) { "共同目标限 500 字。" }
    require(places.size <= 13 && places.all { p -> p.isNotBlank() && p.length <= 20 && p.none { it.isISOControl() } }) {
        "至多 13 个场景，每个场景 1–20 字。"
    }
    require(places.distinctBy { it.lowercase() }.size == places.size) { "地点不能重名。" }
    require((if (places.isEmpty()) place.isEmpty() else place in places) && turns.all { it.place in places } && visits.all { it.place in places }) {
        "当前地点或已有足迹的地点不能移除。"
    }
    require(savedConversations.all { it.place in places }) { "有会话的地点不能移除。" }
    require(notes.length <= 800 && time.length <= 40 && time.none { it.isISOControl() }) { "笔记限 800 字，时间标签限 40 字。" }
}
