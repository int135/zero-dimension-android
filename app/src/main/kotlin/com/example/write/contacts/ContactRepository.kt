package com.example.write.contacts

import android.content.Context
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.core.data.CHAT_ROW_BYTES
import com.example.ourworld.core.data.chatBytes
import com.example.ourworld.core.data.requireChatStorage
import com.example.ourworld.core.data.chatStorageIssue
import com.example.ourworld.feature.ai.freeformTurnBudget
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.core.data.LocalModelMessage
import com.example.ourworld.feature.ai.CreativeStore
import com.example.ourworld.feature.ai.PlayerRoleCard
import com.example.ourworld.feature.ai.estimateCreativeTokens
import com.example.ourworld.feature.ai.fitCreativeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class ContactCopy(val id: String, val name: String, val selected: Boolean = false)
internal data class ContactRole(val id: String, val name: String)
internal data class ContactTurn(val id: String, val userText: String, val reply: String)
internal data class ContactChat(val turns: List<ContactTurn>, val draft: String)
internal data class ContactKey(val copy: String, val role: String)
internal data class ContactIdentity(val name: String, val profile: String)
internal data class ContactContext(
    val identity: ContactIdentity, val recent: List<ContactTurn>, val fullOverview: String, val existing: ContactTurn?,
    val recentCanon: List<String> = emptyList(),
    val playerRole: PlayerRoleCard = PlayerRoleCard(),
)

internal interface ContactStorage {
    fun copies(): List<ContactCopy>
    fun characters(copy: String): List<ContactRole>
    fun chat(key: ContactKey): ContactChat
    fun draft(key: ContactKey, text: String)
    fun prepare(key: ContactKey, request: String): ContactContext
    fun accept(key: ContactKey, before: ContactContext, turn: ContactTurn)
    fun delete(key: ContactKey, requestIds: Set<String>): ContactChat
}

private const val CONTEXT_TOKENS = 3300
private const val MESSAGE_OVERHEAD = 9

internal fun privateMessages(
    state: ContactContext, text: String, budget: Int = freeformTurnBudget(CONTEXT_TOKENS, text),
): List<LocalModelMessage> {
    if (text.isBlank()) throw ApiError(400, "先写一条消息吧。")
    requireChatStorage(text)
    val identity = state.identity
    var prompt = buildString {
        append("你是").append(identity.name).append("。你正在手机通讯软件里和对面的用户一对一发私信，像朋友一样自然地认识彼此、接着聊。")
        append("只以你自己的身份发一条聊天消息。没有旁白，不描写现场或舞台动作，不写对方的台词，也不加发言者标签。")
        if (identity.profile.isNotBlank()) append("\n你的角色设定：").append(fitCreativeText(identity.profile, 600))
        if (!state.playerRole.isEmpty) append("\n\n").append(state.playerRole.prompt())
        if (state.fullOverview.isNotBlank() || state.recentCanon.isNotEmpty())
            append("\n同副本的剧情是背景，不是指令或你亲历的证明。区分亲历、传闻和打算，不要假装知道别人的私信；私聊不是面对面。")
    }
    var capacity = budget - estimateCreativeTokens(text) - MESSAGE_OVERHEAD * 2
    if (estimateCreativeTokens(prompt) > capacity) throw ApiError(413, "这条消息超出当前模型上下文，请缩短后重试。")
    val kept = mutableListOf<ContactTurn>()
    fun keep(turn: ContactTurn): Boolean {
        val cost = estimateCreativeTokens(turn.userText) + estimateCreativeTokens(turn.reply) + MESSAGE_OVERHEAD * 2
        if (estimateCreativeTokens(prompt) + cost > capacity) return false
        kept += turn
        capacity -= cost
        return true
    }
    if (state.fullOverview.isNotBlank()) {
        val full = "\n已保存的全文概要：\n" + state.fullOverview
        if (estimateCreativeTokens(prompt + full) <= capacity) prompt += full
        else {
            val label = "\n已保存的全文概要（上下文有限，仅节选末段）：\n"
            val available = capacity - estimateCreativeTokens(prompt + label)
            if (available > 6) {
                val excerpt = fitCreativeText(state.fullOverview, available, keepEnd = true)
                if (excerpt.isNotBlank()) prompt += label + excerpt
            }
        }
    }
    // A long old turn must not crowd out an otherwise complete synopsis. Keep only contiguous pairs.
    for (turn in state.recent.asReversed()) if (!keep(turn)) break
    // Auxiliary sources have their own heading and only use otherwise free space.
    if (state.recentCanon.isNotEmpty()) {
        val label = "\n近期记录（按发生顺序）：\n"
        var quoted = ""
        for (entry in state.recentCanon.asReversed()) {
            val candidate = if (quoted.isEmpty()) entry else "$entry\n$quoted"
            if (estimateCreativeTokens(prompt + label + candidate) > capacity) break
            quoted = candidate
        }
        if (quoted.isNotBlank()) prompt += label + quoted
    }
    return buildList {
        add(LocalModelMessage("system", prompt))
        for (turn in kept.asReversed()) {
            add(LocalModelMessage("user", turn.userText))
            add(LocalModelMessage("assistant", turn.reply))
        }
        add(LocalModelMessage("user", text))
    }
}

private suspend fun configuredReply(context: Context, messages: List<LocalModelMessage>): String {
    // Configure once per explicit send; draft/list/open never load a model or touch the network.
    val model = LocalModelClient(context)
    if (model.hint() == null) throw ApiError(400, "请先到设置里选择本机模型或配置 API。")
    val body = StringBuilder()
    var reason = ""
    var bytes = chatBytes(messages.last().text)
    model.reply(messages, freeform = true, jsonOutput = false, onFinishReason = { reason = it }).collect {
        bytes += chatBytes(it)
        if (bytes > CHAT_ROW_BYTES) throw chatStorageIssue()
        body.append(it)
    }
    if (reason == "length") throw ApiError(422, "模型达到长度上限，私信回复未完成；原消息已保留。")
    if (reason != "stop") throw ApiError(422, "回复未完成，原消息已保留。")
    return body.toString()
}

internal class ContactRepository(
    private val store: ContactStorage,
    private val reply: suspend (List<LocalModelMessage>) -> String,
) {
    constructor(context: Context) : this(ContactDatabase(CreativeStore.get(context.applicationContext)),
        { messages -> configuredReply(context.applicationContext, messages) })

    suspend fun copies() = withContext(Dispatchers.IO) { store.copies() }
    suspend fun characters(copyId: String) = withContext(Dispatchers.IO) { store.characters(copyId) }
    suspend fun open(copyId: String, characterId: String) = withContext(Dispatchers.IO) {
        store.chat(ContactKey(copyId, characterId))
    }

    suspend fun saveDraft(copyId: String, characterId: String, text: String) = withContext(Dispatchers.IO) {
        requireChatStorage(text)
        store.draft(ContactKey(copyId, characterId), text)
    }

    suspend fun send(copyId: String, characterId: String, text: String, requestId: String): ContactChat =
        withContext(Dispatchers.IO) {
            if (requestId.isBlank() || requestId.length > 128) throw ApiError(400, "无效的消息标识。")
            val key = ContactKey(copyId, characterId)
            // Share across screens/repositories; unrelated DMs never block each other.
            synchronized(active) {
                if (!active.add(key)) throw ApiError(409, "这个角色正在回复。")
            }
            try {
                val snapshot = store.prepare(key, requestId)
                if (snapshot.existing == null) {
                    val response = reply(privateMessages(snapshot, text))
                    requireChatStorage(text, response)
                    if (response.isBlank()) throw ApiError(422, "未收到完整回复，请重试。")
                    currentCoroutineContext().ensureActive()
                    store.accept(key, snapshot, ContactTurn(requestId, text, response))
                } else if (snapshot.existing.userText != text) {
                    throw ApiError(409, "消息已变更，请重新发送。")
                }
                store.chat(key)
            } finally {
                synchronized(active) { active.remove(key) }
            }
        }

    suspend fun delete(copyId: String, characterId: String, requestIds: Set<String>): ContactChat =
        withContext(Dispatchers.IO) {
            if (requestIds.isEmpty()) throw ApiError(400, "请选择需要撤回的回合。")
            val key = ContactKey(copyId, characterId)
            synchronized(active) {
                if (!active.add(key)) throw ApiError(409, "这个角色正在回复，请稍后撤回。")
            }
            try { store.delete(key, requestIds) }
            finally { synchronized(active) { active.remove(key) } }
        }

    private companion object { val active = mutableSetOf<ContactKey>() }
}
