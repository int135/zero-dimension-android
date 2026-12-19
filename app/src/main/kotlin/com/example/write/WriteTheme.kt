package com.example.write

import androidx.compose.foundation.isSystemInDarkTheme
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

// Keep the original OurWorld purple background, surface, and lavender accent.
internal val nightPalette = darkColorScheme(
    primary = Color(0xFFCCBEF1),
    onPrimary = Color(0xFF171420),
    primaryContainer = Color(0xFF3A3154),
    onPrimaryContainer = Color(0xFFF1E9FF),
    secondary = Color(0xFFD1C3E5),
    onSecondary = Color(0xFF281F37),
    secondaryContainer = Color(0xFF3A3154),
    onSecondaryContainer = Color(0xFFF1E9FF),
    tertiary = Color(0xFFEBC1E3),
    onTertiary = Color(0xFF422742),
    tertiaryContainer = Color(0xFF593A57),
    onTertiaryContainer = Color(0xFFFFE2F6),
    background = Color(0xFF171420),
    onBackground = Color(0xFFF1EDF6),
    surface = Color(0xFF241F33),
    onSurface = Color(0xFFF1EDF6),
    surfaceVariant = Color(0xFF3F354E),
    onSurfaceVariant = Color(0xFFC3BAD0),
    surfaceContainerLowest = Color(0xFF13111C),
    surfaceContainerLow = Color(0xFF211C2F),
    surfaceContainer = Color(0xFF282237),
    surfaceContainerHigh = Color(0xFF312940),
    surfaceContainerHighest = Color(0xFF3A3150),
    outline = Color(0xFFA096B0),
    outlineVariant = Color(0xFF554B65),
    surfaceDim = Color(0xFF191524),
    surfaceBright = Color(0xFF423751),
    surfaceTint = Color(0xFFCCBEF1),
    inverseSurface = Color(0xFFEEE7F6),
    inverseOnSurface = Color(0xFF2C233A),
    inversePrimary = Color(0xFF625184),
)

internal val LocalWriteDarkTheme = compositionLocalOf { false }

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
        MaterialTheme(colorScheme = if (dark) nightPalette else daylightPalette, content = content)
    }
}
