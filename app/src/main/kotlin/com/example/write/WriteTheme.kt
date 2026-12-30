package com.example.write

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color

// Core day roles match OurWorldAndroid core/ui/theme/Color.kt and Theme.kt.
// The stand-alone screens reuse those same swatches for their additional surface roles.
private val forestAccent = Color(0xFF41644D)
private val forestAccentBackground = Color(0xFFE5EEE1)
private val forestBackground = Color(0xFFF3F6F0)
private val forestSurface = Color(0xFFFCFEFA)
private val forestText = Color(0xFF23372B)
private val forestMutedText = Color(0xFF58685A)
private val forestBorder = Color(0xFFDCE5D9)

internal val daylightPalette = lightColorScheme(
    primary = forestAccent,
    onPrimary = Color.White,
    primaryContainer = forestAccentBackground,
    onPrimaryContainer = forestText,
    secondary = forestAccent,
    onSecondary = Color.White,
    secondaryContainer = forestAccentBackground,
    onSecondaryContainer = forestText,
    tertiary = forestAccent,
    onTertiary = Color.White,
    tertiaryContainer = forestAccentBackground,
    onTertiaryContainer = forestText,
    background = forestBackground,
    onBackground = forestText,
    surface = forestSurface,
    onSurface = forestText,
    surfaceVariant = forestAccentBackground,
    onSurfaceVariant = forestMutedText,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = forestSurface,
    surfaceContainer = forestBackground,
    surfaceContainerHigh = forestAccentBackground,
    surfaceContainerHighest = forestBorder,
    outline = forestMutedText,
    outlineVariant = forestBorder,
    surfaceDim = forestBorder,
    surfaceBright = forestSurface,
    surfaceTint = forestAccent,
    inverseSurface = forestText,
    inverseOnSurface = forestBackground,
    inversePrimary = forestAccentBackground,
)

// The original app highlights a selected branch with a colored label over a soft tint.
internal const val SelectedSurfaceOpacity = .65f

// Night reading palette: deep plum surfaces and unmistakably lavender text, with clearer edges.
internal val nightPalette = darkColorScheme(
    primary = Color(0xFFCEA9FF),
    onPrimary = Color(0xFF1C102E),
    primaryContainer = Color(0xFF39294F),
    onPrimaryContainer = Color(0xFFE6D7FF),
    secondary = Color(0xFFD1C3E5),
    onSecondary = Color(0xFF281F37),
    secondaryContainer = Color(0xFF39294F),
    onSecondaryContainer = Color(0xFFE6D7FF),
    tertiary = Color(0xFFEBC1E3),
    onTertiary = Color(0xFF422742),
    tertiaryContainer = Color(0xFF593A57),
    onTertiaryContainer = Color(0xFFFFE2F6),
    background = Color(0xFF0B0712),
    onBackground = Color(0xFFDDCFFF),
    surface = Color(0xFF21192F),
    onSurface = Color(0xFFDDCFFF),
    surfaceVariant = Color(0xFF392D4C),
    onSurfaceVariant = Color(0xFFC6B5E9),
    surfaceContainerLowest = Color(0xFF110D1A),
    surfaceContainerLow = Color(0xFF1C1629),
    surfaceContainer = Color(0xFF291F38),
    surfaceContainerHigh = Color(0xFF30243F),
    surfaceContainerHighest = Color(0xFF3D3154),
    outline = Color(0xFFA48AC8),
    outlineVariant = Color(0xFF8C79AB),
    surfaceDim = Color(0xFF191324),
    surfaceBright = Color(0xFF423253),
    surfaceTint = Color(0xFFCEA9FF),
    inverseSurface = Color(0xFFEEE7F6),
    inverseOnSurface = Color(0xFF2C233A),
    inversePrimary = Color(0xFF625184),
)

// A controlled purple selection keeps lavender ink readable on both plain prose and filled chat bubbles.
internal val nightSelectionColors = TextSelectionColors(handleColor = nightPalette.primary,
    backgroundColor = Color(0xFF65489A))

internal val LocalWriteDarkTheme = compositionLocalOf { false }

// Only the page backdrop is darkened; shared component surfaces keep their original ink contrast.
internal val nightPageSurface = Color(0xFF120D1B)

@Composable
internal fun writePageSurfaceColor(): Color =
    if (LocalWriteDarkTheme.current) nightPageSurface else MaterialTheme.colorScheme.surface

internal fun resolveWriteDark(preference: String?, systemDark: Boolean) = when (preference) {
    "night" -> true
    "day" -> false
    else -> systemDark
}

@Composable
internal fun WriteTheme(
    dark: Boolean = isSystemInDarkTheme(),
    bodySize: WriteBodySize = WriteBodySize.MEDIUM,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalWriteDarkTheme provides dark, LocalWriteBodySize provides bodySize) {
        MaterialTheme(colorScheme = if (dark) nightPalette else daylightPalette) {
            val selection = if (dark) nightSelectionColors else LocalTextSelectionColors.current
            CompositionLocalProvider(LocalTextSelectionColors provides selection, content = content)
        }
    }
}
