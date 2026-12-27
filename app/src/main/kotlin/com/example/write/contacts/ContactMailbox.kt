package com.example.write.contacts

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID

internal data class Peer(val copy: String, val role: String)

/** Narrow UI seam: model calls and draft storage still belong to the on-device repository. */
internal interface InboxPort {
    suspend fun copies(): List<ContactCopy>
    suspend fun select(copy: String)
    suspend fun roles(id: String): List<ContactRole>
    suspend fun open(peer: Peer): ContactChat
    suspend fun draft(peer: Peer, text: String)
    suspend fun send(peer: Peer, text: String, requestId: String): ContactChat
    suspend fun delete(peer: Peer, requestIds: Set<String>): ContactChat
}

internal class ContactMailbox(app: Application) : AndroidViewModel(app) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val repository = ContactRepository(app)
    private val catalog = com.example.ourworld.feature.ai.CreativeStore.get(app)
    internal val port: InboxPort = object : InboxPort {
        override suspend fun copies() = catalog.copiesWithSelection().map { (entry, selected) -> ContactCopy(entry.id, entry.name, selected) }
        override suspend fun select(copy: String) { catalog.select(copy) }
        override suspend fun roles(id: String) = repository.characters(id)
        override suspend fun open(peer: Peer) = repository.open(peer.copy, peer.role)
        override suspend fun draft(peer: Peer, text: String) { repository.saveDraft(peer.copy, peer.role, text) }
        override suspend fun send(peer: Peer, text: String, requestId: String) =
            repository.send(peer.copy, peer.role, text, requestId)
        override suspend fun delete(peer: Peer, requestIds: Set<String>) = repository.delete(peer.copy, peer.role, requestIds)
    }
    private val threads = mutableMapOf<Peer, PrivateThread>()
    fun thread(peer: Peer): PrivateThread {
        // Only active/unsaved buffers need to stay resident after changing recipients.
        threads.entries.removeAll { it.key != peer && it.value.evictable }
        return threads.getOrPut(peer) { PrivateThread(peer, port, scope) }
    }
    override fun onCleared() { scope.cancel(); super.onCleared() }
}

/** Each in-flight send has an immutable addressee. Leaving a tab does not reroute or repeat it. */
internal class PrivateThread(private val peer: Peer, private val port: InboxPort, private val scope: CoroutineScope) {
    var turns by mutableStateOf(emptyList<ContactTurn>()); private set
    var ready by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var sending by mutableStateOf(false); private set
    var deleting by mutableStateOf(false); private set
    var draft by mutableStateOf(""); private set
    var issue by mutableStateOf<String?>(null); private set
    var sendError by mutableStateOf(false); private set
    private var saved = ""
    private var draftSave: Job? = null
    private var delivery: Job? = null
    private var attempt: Pair<String, String>? = null
    val evictable: Boolean get() = !loading && !sending && !deleting && draftSave?.isActive != true && saved == draft && attempt == null

    fun open() {
        if (loading || sending || deleting || (ready && (saved != draft || attempt != null))) return
        loading = true; issue = null; sendError = false
        scope.launch {
            try {
                draftSave?.join()
                val snapshot = port.open(peer)
                turns = snapshot.turns; saved = snapshot.draft; draft = saved; ready = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { ready = false; issue = "暂时无法打开这段私聊" }
            finally { loading = false }
        }
    }

    fun edit(value: String) {
        if (!ready || loading || sending || deleting || draft == value) return
        draft = value; issue = null; sendError = false; attempt = null
        if (draftSave?.isActive == true) return
        draftSave = scope.launch {
            try {
                // Coalesce further keystrokes while the first write is in progress.
                while (draft != saved) {
                    val latest = draft
                    port.draft(peer, latest)
                    saved = latest
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { issue = "草稿未保存，文字仍保留在输入框中" }
        }
    }

    fun send() {
        if (!ready || loading || sending || deleting || draft.isBlank()) return
        val text = draft
        val id = attempt?.takeIf { it.first == text }?.second ?: UUID.randomUUID().toString()
        attempt = text to id; sending = true; issue = null; sendError = false
        delivery = scope.launch {
            try {
                draftSave?.join()
                if (saved != text) { port.draft(peer, text); saved = text }
                val snapshot = port.send(peer, text, id)
                turns = snapshot.turns; draft = snapshot.draft; saved = draft; attempt = null
            } catch (e: CancellationException) {
                // A stop can race a completed write. Retrying uses the same operation id.
                throw e
            } catch (e: Exception) {
                sendError = true
                // ApiError texts are sanitized at the source, never show raw transport exceptions.
                issue = (e as? com.example.ourworld.core.data.ApiError)?.message
                    ?: "消息未能送达，请检查设置里的 AI 模型后重试。"
            } finally { sending = false }
        }
    }

    fun delete(requestIds: Set<String>) {
        if (!ready || loading || sending || deleting || requestIds.isEmpty()) return
        deleting = true; issue = null; sendError = false
        scope.launch {
            try {
                draftSave?.join()
                val unsaved = draft.takeIf { it != saved }
                val snapshot = port.delete(peer, requestIds)
                turns = snapshot.turns
                saved = snapshot.draft
                draft = unsaved ?: saved
                attempt = null
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                issue = (e as? com.example.ourworld.core.data.ApiError)?.message ?: "撤回失败，历史记录未更新，请重试。"
            } finally { deleting = false }
        }
    }

    fun stop() { delivery?.cancel() }
}
