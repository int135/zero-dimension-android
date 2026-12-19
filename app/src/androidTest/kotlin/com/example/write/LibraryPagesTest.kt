package com.example.write

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the production bookshelf; no files, books or external accounts are required. */
@RunWith(AndroidJUnit4::class)
class LibraryPagesTest {
    @get:Rule val compose = createEmptyComposeRule()
    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun drag(start: Float, end: Float) = node("library.pages").performTouchInput {
        swipe(Offset(width * start, height * .67f), Offset(width * end, height * .67f), 260)
    }

    @Test fun onlyTabTapsSelectPagesWithoutOpeningTheWriterOrSystemPicker() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val files = inst.addMonitor(IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addDataType("*/*")
        }, Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                compose.onNodeWithContentDescription("作品").performClick()
                node("library.tab.new").assertIsSelected()
                node("library.tab.new").performClick()
                node("library.title").assertDoesNotExist()
                node("library.new").performClick()
                node("library.title").assertIsDisplayed().performTouchInput { swipeRight() }
                node("write-drawer-tools").assertIsNotDisplayed()
                compose.onNodeWithText("取消").performClick() // Back may dismiss the active IME first.
                node("library.title").assertDoesNotExist()

                drag(.82f, .32f)
                node("library.tab.import").performTouchInput { swipe(center, center - Offset(width * .28f, 0f), 140) }
                node("library.tab.new").assertIsSelected()
                node("library.tab.import").performClick()
                node("library.tab.import").assertIsSelected()
                node("library.import").assertIsDisplayed()
                node("library.new").assertDoesNotExist()
                node("library.tab.import").performClick()
                activity.recreate()
                node("library.tab.import").assertIsSelected()
                assertEquals(0, files.hits)

                node("library.import").performClick()
                compose.waitUntil(4000) { files.hits > 0 }
                assertEquals(1, files.hits)
                node("library.tab.import").assertIsSelected()
                node("library.toggleSearch").performClick()
                node("library.tab.new").assertIsSelected()
                node("library.search").assertIsDisplayed()
                pressBack()
            }
        } finally {
            inst.removeMonitor(files)
        }
    }

    @Test fun rightSweepAnywhereOpensDrawerAndLeavesManualLibraryTabUnchanged() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithContentDescription("作品").performClick()
            node("library.tab.import").performClick()
            drag(.199f, .73f)
            node("write-drawer-tools").assertIsDisplayed()
            pressBack()
            node("library.tab.import").assertIsSelected()
            node("library.pages").performTouchInput {
                swipe(Offset(width * .57f, height * .76f), Offset(width * .59f, height * .25f), 260)
            }
            node("library.tab.import").assertIsSelected()
            drag(.62f, .93f)
            node("write-drawer-tools").assertIsDisplayed()
            pressBack()
            node("library.tab.import").assertIsSelected()
            drag(.78f, .38f)
            node("library.tab.import").assertIsSelected()
            node("library.tab.new").performClick()
            node("library.tab.new").assertIsSelected()
        }
    }
}

