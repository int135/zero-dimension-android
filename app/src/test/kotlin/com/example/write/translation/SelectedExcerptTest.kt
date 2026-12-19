package com.example.write.translation

import org.junit.Assert.*
import org.junit.Test

class SelectedExcerptTest {
    @Test fun middleOfOneChineseReplyOnly() {
        val singleReply = "前文不改；写给你看的这一句；后文也不动"
        val target = "这一句"
        val start = singleReply.indexOf(target)
        assertEquals(target, selectedExcerpt(singleReply, start, start + target.length))
    }

    @Test fun reversedHandlesAcrossLinesKeepWhitespaceAndPunctuation() {
        val target = " 空格\r\n  龙🐉，"
        val s = "外" + target + "尾"
        assertEquals(target, selectedExcerpt(s, s.length - 1, 1))
        assertEquals(target, selectedExcerpt(s, 1, s.length - 1))
    }

    @Test fun noSelectionOrInvalidStaleOffsetsNeverExpandToTheBody() {
        val s = "新的一条"
        for ((a,b) in listOf(0 to 0, 3 to 3, -1 to 2, 2 to -1, 1 to 9, 9 to 0))
            assertNull(selectedExcerpt(s, a, b))
        assertNull(selectedExcerpt("", 0, 0))
    }

    @Test fun neverSendHalfASurrogate() {
        val s = "甲🐉乙"
        assertEquals("🐉", selectedExcerpt(s, 3, 1))
        assertNull(selectedExcerpt(s, 2, 3))
        assertNull(selectedExcerpt(s, 1, 2))
        assertNull(selectedExcerpt(s, 2, 2))
    }

    @Test fun explicitSelectAllIsOnlyOneBody() {
        val bodies = listOf("另一条。", "当前这条。", "下一条。")
        assertEquals(bodies[1], selectedExcerpt(bodies[1], 0, bodies[1].length))
        assertNull(selectedExcerpt(bodies[1], 0, bodies.sumOf { it.length }))
    }

    @Test fun noTrimmingOrUnicodeRenormalization() {
        val target = " e\u0301  👩‍💻\n"
        assertEquals(target, selectedExcerpt("1" + target + "2", 1, 1 + target.length))
        assertEquals(" \n ", selectedExcerpt("x \n y", 1, 4))
    }
}
