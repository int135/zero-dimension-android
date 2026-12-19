package com.example.write

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WriteTrailTest {
    @Test fun switchingCreativePeersPreservesBoundChapterAndUniqueSavedHistory() {
        val editor = Route(Page.STUDIO, 2, 16)
        val open = WriteTrail().open(Route(Page.EDIT,2,16)).open(editor)
            .open(Route(Page.SETTINGS)).open(Route(Page.WORLD))
            .creativePeer(Page.CONTACTS).creativePeer(Page.STUDIO).creativePeer(Page.WORLD)
            .creativePeer(Page.NOVEL).creativePeer(Page.CREATIVE_CONFIG)
        assertEquals(listOf(Page.CONTACTS, Page.STUDIO, Page.WORLD), creativePages)
        assertEquals(Page.WORLD, open.current.page) // Drawer-only chapters and settings are not swipe peers.
        val chapters = open.open(Route(Page.NOVEL))
        assertEquals(Page.NOVEL, WriteTrail.restore(chapters.save()).current.page)
        assertEquals(open.current, chapters.back().current)
        assertEquals(open.save(), WriteTrail.restore(open.save()).save())
        assertEquals(editor, open.creativePeer(Page.STUDIO).current)
        assertEquals(editor, open.back().current)
        assertEquals(Route(Page.SETTINGS), open.back().back().current)
    }

    @Test
    fun resumeTheActualChapterAfterCreatingADraft() {
        val trail = WriteTrail().open(Route(Page.EDIT, 3, 6)).open(Route(Page.STUDIO, 3, 9))
        assertEquals(Route(Page.EDIT, 3, 9), WriteTrail.restore(trail.save()).back().current)
    }

    @Test
    fun alternatingReadAndEditDoesNotAccumulateScreens() {
        var trail = WriteTrail().open(Route(Page.SHELF)).open(Route(Page.READ, 1))
        repeat(100) { i ->
            trail = trail.open(Route(Page.EDIT, 1, i + 1L)).open(Route(Page.READ, 1, i + 2L))
        }
        assertEquals(Route(Page.READ, 1, 101), trail.current)
        assertEquals(Route(Page.SHELF), trail.back().current)
        assertFalse(trail.back().back().hasParent)
    }

    @Test
    fun studioOnItsOwnDoesNotInventAChapter() {
        val open = WriteTrail.restore(WriteTrail().open(Route(Page.STUDIO)).save())
        assertEquals(Route(Page.STUDIO), open.current)
        assertFalse(open.hasParent)
        assertEquals(Route(Page.STUDIO), open.back().current)
    }

    @Test
    fun corruptNavigationRestoresToStudio() {
        listOf(emptyList(), listOf("SHELF:0:0", "UNKNOWN:1:2"), listOf("READ:0:0")).forEach {
            assertEquals(Route(Page.STUDIO), WriteTrail.restore(it).current)
        }
    }

    @Test
    fun leavingDirectoryAfterReadingReallyOpensTheShelf() {
        val trail = WriteTrail().open(Route(Page.READ, 7, 12)).open(Route(Page.EDIT, 7, 12))
        val home = trail.open(Route(Page.SHELF))
        assertEquals(Route(Page.SHELF), home.current)
        assertEquals(Route(Page.STUDIO), home.back().current)
        assertFalse(home.back().hasParent)
    }

    @Test fun freshLaunchAndWarmRestoresHaveSeparateRootsAndDestinations() {
        val home = WriteTrail()
        assertEquals(Route(Page.STUDIO), home.current)
        assertFalse(home.hasParent)
        val bound = Route(Page.STUDIO, 6, 12)
        val edit = Route(Page.EDIT, 6, 12)
        val migration = WriteTrail.restore(listOf(Route(Page.SHELF), edit, bound).map { it.encode() })
        val current = home.open(Route(Page.SHELF)).open(edit).open(bound)
        for (entry in listOf(migration, WriteTrail.restore(current.save()))) {
            assertEquals(bound, entry.current)
            assertEquals(edit, entry.back().current)
            assertEquals(Route(Page.SHELF), entry.back().back().current)
            assertEquals(Route(Page.STUDIO), entry.back().back().back().current)
        }
        assertEquals(Route(Page.SHELF), WriteTrail.restore(listOf("SHELF:0:0")).current)
        assertEquals(Route(Page.WORLD), WriteTrail.restore(listOf("SHELF:0:0","STUDIO:0:0","WORLD:0:0")).current)
        assertFalse(current.open(Route(Page.STUDIO)).hasParent)
    }

    @Test
    fun systemBackReturnsThroughSettings() {
        val open = WriteTrail().open(Route(Page.SETTINGS)).open(Route(Page.TRANSFER))
        assertEquals(Route(Page.SETTINGS), open.back().current)
        assertFalse(open.back().back().hasParent)
    }
    @Test
    fun creativeConfigurationIsItsOwnRouteAndDoesNotReplaceTheChat() {
        val chat = Route(Page.STUDIO, 3, 9)
        val stack = WriteTrail().open(chat).open(Route(Page.CREATIVE_CONFIG))
        assertEquals(Route(Page.CREATIVE_CONFIG), WriteTrail.restore(stack.save()).current)
        assertEquals(chat, stack.back().current)
    }
}