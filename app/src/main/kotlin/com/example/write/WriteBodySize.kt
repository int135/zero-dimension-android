package com.example.write

import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

internal const val BODY_SIZE_PREFERENCE = "body_size"

internal enum class WriteBodySize(val key: String, val label: String, private val step: Int) {
    SMALL("small", "小", -2),
    MEDIUM("medium", "中", 0),
    LARGE("large", "大", 2);

    // Keep Android's system scaling: use sp and leave LocalDensity/fontScale untouched.
    fun shiftSp(base: Float): Float = (base + step).coerceAtLeast(1f)

    private fun shift(unit: TextUnit): TextUnit =
        if (step == 0 || !unit.isSp) unit else shiftSp(unit.value).sp

    fun style(base: TextStyle): TextStyle = if (step == 0) base else
        base.copy(fontSize = shift(base.fontSize), lineHeight = shift(base.lineHeight))

    companion object {
        fun stored(value: String?): WriteBodySize = entries.firstOrNull { it.key == value } ?: MEDIUM
    }
}

internal val LocalWriteBodySize = compositionLocalOf { WriteBodySize.MEDIUM }

@Composable
internal fun writeBodyStyle(base: TextStyle = LocalTextStyle.current): TextStyle =
    LocalWriteBodySize.current.style(base)
