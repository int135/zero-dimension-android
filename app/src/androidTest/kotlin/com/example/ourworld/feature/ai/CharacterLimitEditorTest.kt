package com.example.ourworld.feature.ai

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.write.WriteTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CharacterLimitEditorTest {
    @get:Rule val ui = createComposeRule()

    @Test fun legacyOversizeProfileCanBeEditedButNotSavedUntilWithinLimit() {
        val original = "字".repeat(601)
        var committed: String? = null
        ui.setContent {
            WriteTheme {
                var role by remember { mutableStateOf(CreativeCharacter("legacy", "旧角色", original)) }
                CreativeCharacterEditor(role, { role = it }, false, null, {}, {},
                    { _, profile -> committed = profile })
            }
        }
        val input = ui.onNodeWithTag("role.profile.input")
        input.assertTextContains(original)
        ui.onNodeWithText("601/600", substring=true).assertExists()
        ui.onNodeWithText("保存").assertIsNotEnabled()
        assertNull(committed)

        val allowed = "字".repeat(599) + "😀"
        input.performTextReplacement(allowed)
        ui.onNodeWithText("600/600", substring=true).assertExists()
        ui.onNodeWithText("保存").assertIsEnabled()
        ui.onNodeWithText("保存").performClick()
        ui.runOnIdle { assertEquals(allowed, committed) }
    }
}
