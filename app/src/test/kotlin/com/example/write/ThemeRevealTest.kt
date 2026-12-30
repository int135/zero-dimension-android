package com.example.write

import org.junit.Assert.*
import org.junit.Test

class ThemeRevealTest {
    @Test fun explicitThemeWinsOverSystemAndFirstRunFollowsSystem() {
        assertTrue(resolveWriteDark(null, true))
        assertFalse(resolveWriteDark(null, false))
        assertTrue(resolveWriteDark("night", false))
        assertFalse(resolveWriteDark("day", true))
        assertTrue(resolveWriteDark("unsupported-value", true))
    }

    @Test fun oldTransitionExpandsFromButtonToFarthestCorner() {
        assertEquals(500L, THEME_REVEAL_DURATION_MS)
        assertEquals(501f, themeRevealRadius(300, 400, 0f, 0f), 0.01f)
        assertEquals(251f, themeRevealRadius(300, 400, 150f, 200f), 0.01f)
        assertEquals(501f, themeRevealRadius(300, 400, 300f, 400f), 0.01f)
    }
}
