package com.example.write

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState

internal class DrawerExitGuard {
    var saveBeforeExit: ((() -> Unit) -> Unit)? = null

    fun navigate(action: () -> Unit) {
        val save = saveBeforeExit
        if (save == null) action() else save(action)
    }
}

internal val LocalDrawerExitGuard = compositionLocalOf<DrawerExitGuard?> { null }

@Composable
internal fun SaveBeforeDrawerNavigation(save: (() -> Unit) -> Unit) {
    val guard = LocalDrawerExitGuard.current ?: return
    val current = rememberUpdatedState(save)
    DisposableEffect(guard) {
        val registered: (() -> Unit) -> Unit = { next -> current.value(next) }
        guard.saveBeforeExit = registered
        onDispose {
            if (guard.saveBeforeExit === registered) guard.saveBeforeExit = null
        }
    }
}
