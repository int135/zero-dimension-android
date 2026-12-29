package com.example.write

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class WriteBodySizeTest {
    @Test fun defaultUsesMediumAndSelectionRoundTrips() {
        val baseline = TextStyle(fontSize = 16.sp, lineHeight = 24.sp)
        assertEquals(WriteBodySize.MEDIUM, WriteBodySize.stored(null))
        assertEquals(WriteBodySize.MEDIUM, WriteBodySize.stored("invalid"))
        assertSame(baseline, WriteBodySize.SMALL.style(baseline))
        assertEquals(18.sp, WriteBodySize.stored(null).style(baseline).fontSize)
        for (size in WriteBodySize.entries) assertEquals(size, WriteBodySize.stored(size.key))
    }

    @Test fun changesOnlyScalableContentMeasures() {
        val baseline = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
        val small = WriteBodySize.SMALL.style(baseline)
        val medium = WriteBodySize.MEDIUM.style(baseline)
        val large = WriteBodySize.LARGE.style(baseline)
        assertEquals(16.sp, small.fontSize)
        assertEquals(24.sp, small.lineHeight)
        assertEquals(18.sp, medium.fontSize)
        assertEquals(26.sp, medium.lineHeight)
        assertEquals(20.sp, large.fontSize)
        assertEquals(28.sp, large.lineHeight)
        assertEquals(FontWeight.Bold, large.fontWeight)
        assertEquals(TextUnit.Unspecified, WriteBodySize.LARGE.style(TextStyle()).fontSize)
        assertEquals(19f, WriteBodySize.SMALL.shiftSp(19f), 0f)
        assertEquals(21f, WriteBodySize.MEDIUM.shiftSp(19f), 0f)
        assertEquals(23f, WriteBodySize.LARGE.shiftSp(19f), 0f)
    }
}
