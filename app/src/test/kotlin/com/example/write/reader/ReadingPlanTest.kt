package com.example.write.reader

import org.junit.Assert.*
import org.junit.Test

class ReadingPlanTest {
    private val prologue = Section(12, "序", "卷一", 100)
    private val body = Section(85, "远方", "卷一", 900)
    private val plan = ReadingPlan(listOf(prologue, body))
    private val saved = ReadingSpot(85, 1, 240, 51, 50, 10000)

    @Test fun emptyBookHasNoReaderTarget() {
        val empty = ReadingPlan(emptyList())
        assertNull(empty.locate(85, saved))
        assertTrue(empty.window(0, 1).isEmpty())
    }

    @Test fun explicitNavigationOverridesResume() {
        assertEquals(ReadingSpot(12, 0), plan.locate(12, saved))
        assertEquals(ReadingSpot(85, 1), plan.locate(85, saved))
        assertEquals(saved, plan.locate(null, saved))
    }

    @Test fun bookmarkSurvivesReorderingAndDeletionFallsBackSafely() {
        val moved = ReadingPlan(listOf(body, prologue))
        assertEquals(saved.copy(ordinal = 0), moved.locate(null, saved))
        assertEquals(0, moved.indexOf(85))
        assertEquals(ReadingSpot(12, 0), ReadingPlan(listOf(prologue)).locate(85, saved))
        assertEquals(ReadingSpot(12, 0), plan.locate(99999, null))
    }

    @Test fun progressIsWeightedAndOnlyEndsOnLastChapter() {
        assertEquals(0, plan.percent(0, -1, 0, false))
        assertEquals(10, plan.percent(0, 100, 100, true))
        assertEquals(10, plan.percent(1, -1, 900, false))
        assertEquals(55, plan.percent(1, 450, 900, false))
        assertEquals(99, plan.percent(1, 5000, 900, false))
        assertEquals(100, plan.percent(1, 899, 900, true))
    }

    @Test fun paragraphsPreserveSourceOffsetsAndIndentation() {
        val source = "　　海面。\r\n\n风来。\r  \r\n雨落。"
        val parts = splitPassages(source)
        assertEquals(listOf("　　海面。", "风来。", "雨落。"), parts.map { it.text })
        assertTrue(parts.all { source.startsWith(it.text, it.start) && it.paragraphEnd })
        assertEquals(-1, parts.indexAt(-1))
        assertEquals(1, parts.indexAt(source.indexOf("风")))
        assertEquals(1, parts.indexAt(source.indexOf("来")))
        assertEquals(2, parts.indexAt(5000))
        assertTrue(splitPassages("\n\r\n   \n　").isEmpty())
    }

    @Test fun longLinesAreBoundedAndNeverSplitEmoji() {
        val raw = "字".repeat(319) + "🌊" + "海".repeat(3000) + "🌸"
        val parts = splitPassages(raw)
        assertTrue(parts.size > 2)
        assertEquals(raw, parts.joinToString("") { it.text })
        assertTrue(parts.all {
            it.text.length <= 320 && !it.text.first().isLowSurrogate() && !it.text.last().isHighSurrogate()
        })
        assertFalse(parts.first().paragraphEnd)
        assertTrue(parts.last().paragraphEnd)
    }

    @Test fun largeBookNeedsOnlyNearbyChaptersAndViewportStaysAnchored() {
        val huge = ReadingPlan(List(10000) { body.copy(id = it.toLong(), wordCount = 250000) })
        assertEquals(0..1, huge.window(0, 0))
        assertEquals(117..121, huge.window(118, 120))
        assertEquals(9998..9999, huge.window(9999, 9999))
        assertEquals(50, huge.percent(5000, 0, 100, false))
        assertEquals(10007, shiftedRow(7, 0, 10000))
        assertEquals(7, shiftedRow(10007, 10000, 0))
    }

    @Test fun malformedBookmarksAndOutOfRangeStylesAreSafe() {
        val pin = Pin(123, 550)
        assertEquals(pin, Pin.decode(pin.encode()))
        listOf("", "123", "-5:0", "12:-2", "1:2:3", "abc:0").forEach { assertNull(Pin.decode(it)) }
        assertEquals(ReaderStyle(14, 23, 2), ReaderStyle(-10, 50, 50).checked())
    }
}
