package com.example.write.translation

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.write.localai.LocalModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal interface TranslationUiSource {
    suspend fun options(): TranslationModels
    suspend fun select(id: String)
    suspend fun importModel(uri: Uri, progress: (String) -> Unit): TranslationModel
    suspend fun translate(text: String, direction: TranslationDirection, progress: (TranslationProgress) -> Unit): String
}

internal class LocalTranslationUiSource(context: Context) : TranslationUiSource {
    private val models = TranslationLibrary(context)
    private val engine = TranslationEngine(context)
    override suspend fun options() = models.options()
    override suspend fun select(id: String) = models.select(id)
    override suspend fun importModel(uri: Uri, progress: (String) -> Unit) = models.importModel(uri, progress)
    override suspend fun translate(text: String, direction: TranslationDirection, progress: (TranslationProgress) -> Unit) =
        engine.translate(text, direction, progress)
}

internal enum class TranslationWork { READING, SELECTING, IMPORTING, TRANSLATING }

internal fun suggestTranslationDirection(text: String): TranslationDirection {
    val han = text.codePoints().filter { Character.isIdeographic(it) }.count()
    val latin = text.count { it in 'A'..'Z' || it in 'a'..'z' }
    return if (latin >= 1 && latin > han * 2) TranslationDirection.EN_TO_ZH else TranslationDirection.ZH_TO_EN
}

internal class TranslationUi(
    private val source: TranslationUiSource,
    private val scope: CoroutineScope,
    initialText: String = "",
) {
    var models by mutableStateOf<TranslationModels?>(null)
        private set
    var direction by mutableStateOf(suggestTranslationDirection(initialText))
        private set
    var input by mutableStateOf(initialText)
        private set
    var result by mutableStateOf("")
        private set
    var picker by mutableStateOf(false)
        private set
    var work by mutableStateOf<TranslationWork?>(null)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    val progress = MutableStateFlow<String?>(null)
    private var job: Job? = null

    val mayTranslate get() = work == null && models?.supported == true && models?.selected != null &&
        input.isNotBlank() && input.length <= TRANSLATION_TEXT_LIMIT

    fun reload() = run(TranslationWork.READING) { models = source.options() }

    fun chooseModel() {
        if (work != null) return
        picker = true
        reload()
    }

    fun hidePicker() {
        if (work == null) { picker = false; problem = null }
    }

    fun select(id: String) = run(TranslationWork.SELECTING) {
        source.select(id)
        models = source.options()
        picker = false
    }

    fun importModel(uri: Uri) = run(TranslationWork.IMPORTING) {
        source.importModel(uri) { progress.value = it }
        models = source.options()
        // Never change the user's active model merely because another file was imported.
    }

    fun filePickerUnavailable() { problem = "找不到本机文件选择器。" }

    fun changeText(value: String) {
        if (work != null || value == input) return
        input = value
        result = ""
        problem = if (value.length > TRANSLATION_TEXT_LIMIT) "每次最多 $TRANSLATION_TEXT_LIMIT 字符。" else null
    }

    fun changeDirection(value: TranslationDirection) {
        if (work != null || value == direction) return
        direction = value
        result = ""
        problem = null
    }

    fun translate() {
        if (!mayTranslate) return
        val words = input
        val target = direction
        run(TranslationWork.TRANSLATING) {
            result = ""
            val translated = source.translate(words, target) {
                progress.value = "正在翻译 ${it.completed} / ${it.total}"
            }
            currentCoroutineContext().ensureActive()
            result = translated
        }
    }

    fun cancel() {
        if (work == TranslationWork.IMPORTING || work == TranslationWork.TRANSLATING) job?.cancel()
    }

    private fun run(kind: TranslationWork, task: suspend () -> Unit) {
        if (work != null) return
        problem = null
        work = kind
        progress.value = null
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = when (e) {
                    is TranslationIssue -> e.message
                    else -> LocalModels.errorText(e)
                }
            } catch (e: OutOfMemoryError) {
                problem = LocalModels.errorText(e)
            } catch (e: LinkageError) {
                problem = LocalModels.errorText(e)
            } finally {
                progress.value = null
                work = null
            }
        }
    }
}
