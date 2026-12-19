package com.example.write.novel

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.CreativeStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class NovelCutoff(val copyId: String, val source: NovelSource, val sourceId: String)
internal data class NovelCopyChoice(val id: String, val name: String)
internal enum class NovelStage { CHAPTERS, MATERIALS, PREVIEW, DRAFT, READ }
internal enum class NovelWork { LOADING, WRITING, SAVING }

internal interface NovelUiStore {
    suspend fun copies(): List<NovelCopyChoice>
    suspend fun choose(copyId: String): NovelBook = book(copyId)
    suspend fun book(copyId: String?): NovelBook
    suspend fun preview(copyId: String, through: Long): NovelWindow
    suspend fun preview(cutoff: NovelCutoff): NovelWindow
    suspend fun save(window: NovelWindow, title: String, text: String): NovelChapter
}

internal class AndroidNovelUiStore(private val context: Context) : NovelUiStore {
    private val repo = NovelRepository(context)
    override suspend fun copies() = CreativeStore.get(context).copies().map { NovelCopyChoice(it.id, it.name) }
    override suspend fun book(copyId: String?) = repo.load(copyId)
    override suspend fun choose(copyId: String): NovelBook {
        CreativeStore.get(context).select(copyId)
        return repo.load(copyId)
    }
    override suspend fun preview(copyId: String, through: Long) = repo.window(copyId, through)
    override suspend fun preview(cutoff: NovelCutoff) = repo.windowFor(cutoff.copyId, cutoff.source, cutoff.sourceId)
    override suspend fun save(window: NovelWindow, title: String, text: String) = repo.save(window, title, text)
}

internal typealias NovelUiWriter = suspend (NovelWindow, (NovelProgress) -> Unit) -> NovelChapterPreview

internal class NovelUiController(
    private val store: NovelUiStore,
    private val write: NovelUiWriter,
    private val scope: CoroutineScope,
    val origin: NovelCutoff?,
) {
    var stage by mutableStateOf(if (origin == null) NovelStage.CHAPTERS else NovelStage.PREVIEW)
        private set
    var book by mutableStateOf<NovelBook?>(null)
        private set
    var window by mutableStateOf<NovelWindow?>(null)
        private set
    var chapter by mutableStateOf<NovelChapter?>(null)
        private set
    var copies by mutableStateOf<List<NovelCopyChoice>?>(null)
        private set
    var progress by mutableStateOf<NovelProgress?>(null)
        private set
    var work by mutableStateOf<NovelWork?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var title by mutableStateOf("")
    var body by mutableStateOf("")
    var confirmExit by mutableStateOf<(() -> Unit)?>(null)
        private set
    private var job: Job? = null

    fun start() = run(NovelWork.LOADING) {
        val start = origin
        book = store.book(start?.copyId)
        if (start != null) window = store.preview(start)
    }

    fun chooseCopy() = run(NovelWork.LOADING) { copies = store.copies() }

    fun hideCopies() {
        if (work != null) return
        copies = null
        error = null
    }

    fun selectCopy(id: String) = run(NovelWork.LOADING) {
        book = store.choose(id)
        copies = null
        stage = NovelStage.CHAPTERS
    }

    fun openMaterials() = run(NovelWork.LOADING) {
        val fresh = store.book(book?.copyId)
        book = fresh
        stage = NovelStage.MATERIALS
    }

    fun preview(through: Long) {
        val id = book?.copyId ?: return
        run(NovelWork.LOADING) {
            window = store.preview(id, through)
            stage = NovelStage.PREVIEW
        }
    }

    fun openChapter(saved: NovelChapter) {
        if (work != null) return
        chapter = saved
        error = null
        stage = NovelStage.READ
    }

    fun generate() {
        val selected = window ?: return
        run(NovelWork.WRITING) {
            val draft = write(selected) { progress = it }
            title = draft.title
            body = draft.body
            stage = NovelStage.DRAFT
        }
    }

    fun stop() {
        if (work == NovelWork.WRITING) job?.cancel()
    }

    fun save() {
        val selected = window ?: return
        if (stage != NovelStage.DRAFT || title.isBlank() || body.isBlank()) return
        val title = title.trim()
        val body = body
        run(NovelWork.SAVING) {
            val accepted = store.save(selected, title, body)
            val old = book
            if (old != null) {
                book = old.copy(chapters = old.chapters + accepted,
                    materials = old.materials.filter { it.seq > accepted.through })
            }
            this.title = ""
            this.body = ""
            window = null
            chapter = accepted
            stage = NovelStage.READ
        }
    }

    fun beforeExit(exit: () -> Unit) {
        if (work != null) return
        if (stage == NovelStage.DRAFT) confirmExit = exit else exit()
    }

    fun handleBack(exit: () -> Unit) {
        beforeExit {
            error = null
            when (stage) {
                NovelStage.CHAPTERS -> exit()
                NovelStage.MATERIALS -> stage = NovelStage.CHAPTERS
                NovelStage.PREVIEW -> if (origin != null) exit() else {
                    window = null
                    stage = NovelStage.MATERIALS
                }
                NovelStage.DRAFT -> {
                    title = ""
                    body = ""
                    stage = NovelStage.PREVIEW
                }
                NovelStage.READ -> if (origin != null) exit() else {
                    chapter = null
                    stage = NovelStage.CHAPTERS
                }
            }
        }
    }

    fun dismissExit() { confirmExit = null }
    fun discard() {
        val exit = confirmExit ?: return
        confirmExit = null
        exit()
    }

    private fun run(mode: NovelWork, task: suspend () -> Unit) {
        if (work != null) return
        work = mode
        error = null
        progress = null
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = when (e) {
                    is ApiError, is NovelWritingIssue -> e.message ?: "操作未完成，请重试。"
                    else -> "操作未完成，请重试。"
                }
            } finally {
                work = null
                progress = null
            }
        }
    }
}

internal fun nextNovelChapterLabel(book: NovelBook?): String =
    "第 ${(book?.chapters?.size ?: 0) + 1} 章"
