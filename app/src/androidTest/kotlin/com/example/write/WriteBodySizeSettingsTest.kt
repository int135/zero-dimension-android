package com.example.write

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WriteBodySizeSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun settingsOffersThreeLiveSelections() {
        compose.setContent {
            var size by remember { mutableStateOf(WriteBodySize.MEDIUM) }
            WriteTheme(bodySize = size) {
                WriteSettings({}, size, { size = it }, {}, {}, {})
            }
        }
        compose.onNodeWithTag("settings.body-size.medium").assertIsSelected()
        compose.onNodeWithTag("settings.body-size.small").performClick().assertIsSelected()
        compose.onNodeWithTag("settings.body-size.large").performClick().assertIsSelected()
    }
}
