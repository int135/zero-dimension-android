package com.example.ourworld.feature.ai

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/** 超限内容可修订，但不能保存。此组件只用于普通角色卡。 */
@Composable
internal fun CharacterProfileField(
    value: String, onChange: (String) -> Unit, length: Int, label: String, enabled: Boolean,
    minLines: Int, placeholder: String? = null,
) {
    val excess = length - CREATIVE_CHARACTER_PROFILE_LIMIT
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, enabled = enabled,
        minLines = minLines, maxLines = 6, isError = excess > 0,
        placeholder = if (placeholder == null) null else ({ Text(placeholder) }),
        supportingText = {
            Text("$length/$CREATIVE_CHARACTER_PROFILE_LIMIT" + if (excess > 0) " · 超出 $excess 字，无法保存" else "")
        },
        modifier = Modifier.fillMaxWidth().testTag("role.profile.input"),
    )
}
