package com.example.write.transfer

import com.example.write.workspace.BookSnapshot
import com.example.write.workspace.ChapterSnapshot
import com.example.write.workspace.VolumeSnapshot
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineTransferTest {
    private val book = BookSnapshot("云之外", "作者", "私密简介", listOf(
        VolumeSnapshot("同名卷"),
        VolumeSnapshot("同名卷", listOf(
            ChapterSnapshot("同名章", "正文🌊\n　有缩进\n", "内部提纲", true, listOf("草稿甲", "草稿乙")),
            ChapterSnapshot("同名章", ""),
        )),
    ))

    private fun encode(snapshot: BookSnapshot = book) =
        ByteArrayOutputStream().also { BookArchive.write(snapshot, it) }.toByteArray()

    private fun decode(bytes: ByteArray, name: String = "sample.wbook") =
        BookDocuments.read(bytes.inputStream(), name)

    @Test fun backupPreservesOrderEmptyVolumeDuplicatesOutlinesAndDrafts() {
        val data = encode()
        assertEquals(book, decode(data))
        assertEquals(book, decode(data, "unknown.bin"))
        assertArrayEquals(data, encode(decode(data)))
    }

    @Test fun rejectEveryTruncationAndTrailingData() {
        val data = encode()
        for (n in data.indices) {
            assertThrows(IllegalArgumentException::class.java) { decode(data.copyOf(n)) }
        }
        assertThrows(IllegalArgumentException::class.java) { decode(data + 0.toByte()) }
    }

    @Test fun rejectCorruptionAndForgedLengthsBeforeAllocation() {
        val data = encode()
        val changed = data.copyOf()
        changed[changed.lastIndex] = (changed.last().toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) { decode(changed) }
        for ((offset, value) in listOf(0 to 1, 8 to 2, 12 to Int.MAX_VALUE, 12 to -1)) {
            val forged = data.copyOf()
            ByteBuffer.wrap(forged).putInt(offset, value)
            assertThrows(IllegalArgumentException::class.java) { decode(forged) }
        }
        assertThrows(IllegalArgumentException::class.java) { decode("普通文本".encodeToByteArray()) }
    }

    @Test fun exportedTxtContainsOnlyReadingMaterial() {
        val output = ByteArrayOutputStream()
        BookDocuments.writeText(book, output)
        val text = output.toString("UTF-8")
        assertTrue("云之外" in text && "正文🌊" in text && "作者" in text)
        assertFalse("内部提纲" in text || "草稿" in text || "私密简介" in text)
        assertEquals("A_B__C", BookDocuments.suggestedName("..A/B:*C."))
    }

    @Test fun chineseChapterAndVolumeBoundariesPreserveText() {
        val raw = "\uFEFF引子\r\n第一卷 海岸\r\n第1章 风\r\n　　正文\r\n\r\n下一段\r\n第二章\r\n第二卷\r\n第十回 秋日\r\n尾声"
        val parsed = decode(raw.encodeToByteArray(), "小说.txt")
        assertEquals("小说", parsed.title)
        assertEquals(listOf("正文", "第一卷 海岸", "第二卷"), parsed.volumes.map { it.title })
        val chapters = parsed.volumes.flatMap { it.chapters }
        assertEquals(listOf("序章", "第1章 风", "第二章", "第十回 秋日"), chapters.map { it.title })
        assertEquals(listOf("引子", "　　正文\n\n下一段", "", "尾声"), chapters.map { it.body })
    }

    @Test fun markdownHeadingsRespectCodeFences() {
        val raw = "# 书名\n## 海\n### 风\n开头\n~~~text\n### 不分章\n第十章\n~~~\n结尾\n### 雨\n尾声"
        val parsed = decode(raw.encodeToByteArray(), "文稿.md")
        assertEquals("书名", parsed.title)
        assertEquals("海", parsed.volumes.single().title)
        val sections = parsed.volumes.single().chapters
        assertEquals(listOf("风", "雨"), sections.map { it.title })
        assertTrue("### 不分章\n第十章" in sections[0].body)
    }

    @Test fun rejectEmptyBinaryInvalidUnicodeOrWrongExtension() {
        listOf("\n   \r", "\u0000bad", "").forEach {
            assertThrows(IllegalArgumentException::class.java) { decode(it.encodeToByteArray(), "empty.txt") }
        }
        assertThrows(IllegalArgumentException::class.java) { decode("a".encodeToByteArray(), "file.db") }
        assertThrows(CharacterCodingException::class.java) { decode(byteArrayOf(0xc0.toByte()), "bad.txt") }
    }

    @Test fun optionalLegacyEncodingAndUtf16Bom() {
        val raw = "第一章\n中文内容"
        val gb = raw.toByteArray(Charset.forName("GB18030"))
        val utf16 = raw.toByteArray(Charsets.UTF_16)
        val parsed = BookDocuments.read(gb.inputStream(), "旧.txt", gb18030 = true)
        assertEquals(parsed, decode(utf16, "旧.txt"))
        assertEquals("中文内容", parsed.volumes.single().chapters.single().body)
    }

    @Test fun splitLongPlainTextWithoutBreakingSurrogatePair() {
        val raw = "甲".repeat(249_999) + "🌊乙"
        val parts = decode(raw.encodeToByteArray(), "长篇.txt").volumes.single().chapters
        assertEquals(2, parts.size)
        assertEquals(raw, parts.joinToString("") { it.body })
        assertEquals("🌊乙", parts.last().body)
        assertEquals(parts, decode(encode(BookSnapshot("书", volumes = listOf(VolumeSnapshot("卷", parts)))))
            .volumes.single().chapters)
    }

    @Test fun oversizedAndMalformedInputsNeverProduceAnImport() {
        assertThrows(IllegalArgumentException::class.java) {
            encode(book.copy(volumes = List(1_001) { VolumeSnapshot("卷") }))
        }
        assertThrows(IllegalArgumentException::class.java) {
            decode("第一章\n".repeat(10_001).encodeToByteArray(), "many.txt")
        }
        assertThrows(IllegalArgumentException::class.java) {
            encode(book.copy(title = " "))
        }
        assertThrows(IllegalArgumentException::class.java) {
            encode(book.copy(description = "x".repeat(20_001)))
        }
    }
}
