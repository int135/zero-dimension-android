package com.example.write

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import com.example.write.localai.AiSettings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.write.transfer.BookArchive
import com.example.write.workspace.WorkspaceStore
import java.io.ByteArrayOutputStream
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Run only in an isolated test install. Launches the production Activity, not a demo Composable.
 * No mock network, model, or store. Two optional stages also allow a host-controlled force-stop.
 */
@RunWith(AndroidJUnit4::class)
class OfflineFlowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun offline() {
        // Fresh isolated installation: optional API access exists but is not enabled.
        check(!AiSettings.read(context).enabled)
        @Suppress("DEPRECATION")
        val permissions = context.packageManager.getPackageInfo(
            context.packageName, PackageManager.GET_PERMISSIONS,
        ).requestedPermissions.orEmpty()
        check(Manifest.permission.INTERNET in permissions)
        check(Manifest.permission.ACCESS_NETWORK_STATE !in permissions)
        check(!android.security.NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted)
        check(context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP == 0)
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag).also {
        compose.waitUntil(60_000L) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun checkReading(sentence: String) {
        node("reader.screen").assertIsDisplayed()
        compose.waitUntil(60_000L) {
            compose.onAllNodes(hasText(sentence, substring = true), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun writeReadAndReopen() {
        offline()
        val args = InstrumentationRegistry.getArguments()
        val stage = args.getString("offlineStage").orEmpty()
        require(stage in setOf("", "create", "reopen"))
        val token = if (stage.isEmpty()) UUID.randomUUID().toString() else {
            UUID.fromString(requireNotNull(args.getString("offlineRun"))).toString()
        }
        val title = "离线样书-" + token
        val sentence = "潮水退去，星光还在。"
        val store = WorkspaceStore(context)
        var id: Long? = null
        var keep = false
        try {
            if (stage != "reopen") {
                check(store.books().none { it.title == title }) { "Use a fresh test UUID." }
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.onNodeWithContentDescription("作品").performClick()
                    node("library.new").performClick()
                    node("library.title").performTextInput(title)
                    node("library.save").performClick()
                    node("workspace.addVolume").performClick()
                    node("workspace.name").performTextInput("第二卷")
                    node("workspace.confirm").performClick()
                    compose.waitUntil(60_000L) {
                        compose.onAllNodes(hasTestTag("workspace.name")).fetchSemanticsNodes().isEmpty() &&
                            compose.onAllNodes(hasText("第二卷", substring = true)).fetchSemanticsNodes().isNotEmpty()
                    }
                    node("workspace.addChapter").performClick()
                    node("workspace.name").performTextInput("海岸")
                    node("workspace.confirm").performClick()
                    node("workspace.body").performTextInput(sentence)
                    node("workspace.read").performClick()
                    checkReading(sentence)
                    id = store.books().single { it.title == title }.id
                }
                if (stage == "create") {
                    keep = true
                    return
                }
            }

            val reopened = WorkspaceStore(context)
            val bookId = reopened.books().single { it.title == title }.id
            id = bookId
            val original = reopened.exportBook(bookId)
            assertEquals("第二卷", original.volumes.last().title)
            val chapter = original.volumes.last().chapters.single()
            assertEquals("海岸", chapter.title)
            assertEquals(sentence, chapter.body)

            ActivityScenario.launch(MainActivity::class.java).use {
                compose.onNodeWithContentDescription("作品").performClick()
                node("library.toggleSearch").performClick()
                node("library.search").performTextReplacement(title)
                node("library.book.$bookId").performClick()
                checkReading(sentence)
            }

            val bytes = ByteArrayOutputStream().also { BookArchive.write(original, it) }.toByteArray()
            val clone = reopened.importBook(BookArchive.read(bytes.inputStream()))
            try {
                assertNotEquals(bookId, clone)
                assertEquals(original, reopened.exportBook(clone))
                assertEquals(original, reopened.exportBook(bookId))
            } finally {
                reopened.deleteBook(clone)
            }
        } finally {
            if (!keep) id?.let(store::deleteBook)
        }
    }
}
