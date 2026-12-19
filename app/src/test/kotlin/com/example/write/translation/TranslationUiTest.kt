package com.example.write.translation

import android.net.Uri
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TranslationUiTest {
    private val local = TranslationModel("dedicated", "我的模型", 4200, false)
    private val shared = TranslationModel("writing", "写作模型", 8400, true)
    private val remembered = TranslationModels(listOf(local, shared), null, true)

    @Test fun requiresChoiceAndExplicitTranslateAndRetainsDirection() = runBlocking {
        var chosen: String? = null
        var calls = 0
        val ui = TranslationUi(object : TranslationUiSource {
            override suspend fun options() = remembered.copy(selectedId = chosen)
            override suspend fun select(id: String) { chosen = id }
            override suspend fun importModel(uri: Uri, progress: (String) -> Unit) = error("unexpected import")
            override suspend fun translate(text: String, direction: TranslationDirection, progress: (TranslationProgress) -> Unit): String {
                calls++
                assertEquals("A game day", text)
                assertEquals(TranslationDirection.EN_TO_ZH, direction)
                assertEquals(local.id, chosen)
                return "游戏的一天"
            }
        }, this)
        ui.reload()
        ui.changeDirection(TranslationDirection.EN_TO_ZH)
        ui.changeText("A game day")
        ui.translate()
        assertEquals(0, calls)
        ui.chooseModel()
        ui.select(local.id)
        assertEquals(0, calls)
        ui.translate()
        assertEquals(1, calls)
        assertEquals("游戏的一天", ui.result)
        ui.changeText("Another day")
        assertTrue(ui.result.isEmpty())
    }

    @Test fun contextualPassagePreservesExactTextAndDoesNotAutoRun() = runBlocking {
        val original = "  Hello.\nKeep this line.  "
        var calls = 0
        val ui = TranslationUi(object : TranslationUiSource {
            override suspend fun options() = remembered.copy(selectedId = local.id)
            override suspend fun select(id: String) = error("Context cannot select a model")
            override suspend fun importModel(uri: Uri, progress: (String) -> Unit) = error("Context cannot import a model")
            override suspend fun translate(text: String, direction: TranslationDirection, progress: (TranslationProgress) -> Unit): String {
                calls++
                assertEquals(original, text)
                assertEquals(TranslationDirection.EN_TO_ZH, direction)
                return "你好。"
            }
        }, this, initialText = original)
        ui.reload()
        assertEquals(0, calls)
        assertTrue(ui.mayTranslate)
        ui.translate()
        assertEquals(1, calls)
        assertEquals(original, ui.input)
        assertEquals("你好。", ui.result)
        assertEquals(listOf(" 原文甲 ", "原文乙 "), translationParagraphs(" 原文甲 \r\n\r\n原文乙 "))
    }

    @Test fun cancellationLeavesInputAndNoPartialResult() = runBlocking {
        val ui = TranslationUi(object : TranslationUiSource {
            override suspend fun options() = remembered.copy(selectedId = shared.id)
            override suspend fun select(id: String) = Unit
            override suspend fun importModel(uri: Uri, progress: (String) -> Unit) = error("unexpected import")
            override suspend fun translate(text: String, direction: TranslationDirection, progress: (TranslationProgress) -> Unit): String {
                progress(TranslationProgress(1, 2))
                awaitCancellation()
            }
        }, this)
        ui.reload()
        ui.changeText("雪落下来")
        ui.translate()
        assertEquals(TranslationWork.TRANSLATING, ui.work)
        ui.cancel()
        kotlinx.coroutines.yield()
        assertNull(ui.work)
        assertEquals("雪落下来", ui.input)
        assertTrue(ui.result.isEmpty())
        assertNull(ui.problem)
    }
}
