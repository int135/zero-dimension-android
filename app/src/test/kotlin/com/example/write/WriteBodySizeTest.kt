package com.example.write

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class WriteBodySizeTest {
    @Test fun defaultIsUnchangedAndSelectionRoundTrips() {
        val baseline = TextStyle(fontSize = 16.sp, lineHeight = 24.sp)
        assertSame(baseline, WriteBodySize.stored(null).style(baseline))
        assertSame(baseline, WriteBodySize.stored("invalid").style(baseline))
        for (size in WriteBodySize.entries) assertEquals(size, WriteBodySize.stored(size.key))
    }

    @Test fun changesOnlyScalableContentMeasures() {
        val baseline = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
        val small = WriteBodySize.SMALL.style(baseline)
        val large = WriteBodySize.LARGE.style(baseline)
        assertEquals(14.sp, small.fontSize)
        assertEquals(22.sp, small.lineHeight)
        assertEquals(18.sp, large.fontSize)
        assertEquals(26.sp, large.lineHeight)
        assertEquals(FontWeight.Bold, large.fontWeight)
        assertEquals(TextUnit.Unspecified, WriteBodySize.LARGE.style(TextStyle()).fontSize)
        assertEquals(17f, WriteBodySize.SMALL.shiftSp(19f), 0f)
        assertEquals(21f, WriteBodySize.LARGE.shiftSp(19f), 0f)
    }
}
