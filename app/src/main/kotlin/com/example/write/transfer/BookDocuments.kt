package com.example.write.transfer

import com.example.write.workspace.BookSnapshot
import com.example.write.workspace.ChapterSnapshot
import com.example.write.workspace.VolumeSnapshot
import java.io.BufferedReader
import java.io.FilterReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.Reader
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

internal object BookDocuments {
    private val chapter = Regex("""^第[○〇零一二三四五六七八九十百千万两壹贰叁肆伍陆柒捌玖拾0-9０-９]{1,20}([卷部章回节]).*$""")
    private val headings = Regex("""^(#{1,3})\s+(.+)$""")
    private val invalidFile = Regex("""[\\/:*?"<>|\p{Cc}]""")

    fun suggestedName(title: String): String {
        val short = title.replace(invalidFile, "_").trim(' ', '.').take(64).trimEnd { it.isHighSurrogate() }
        return short.ifBlank { "作品" }
    }

    fun read(input: InputStream, filename: String, gb18030: Boolean = false): BookSnapshot {
        val source = input.buffered()
        val ext = filename.substringAfterLast('.', "").lowercase()
        if (ext == "wbook" || BookArchive.hasMagic(source)) return BookArchive.read(source)
        require(ext in setOf("", "txt", "md", "markdown")) { "请选择 TXT、Markdown 或 .wbook 作品备份" }
        source.mark(3)
        val a = source.read()
        val b = source.read()
        val c = source.read()
        source.reset()
        val (encoding, bom) = when {
            a == 0xef && b == 0xbb && c == 0xbf -> Charsets.UTF_8 to 3
            a == 0xff && b == 0xfe -> Charsets.UTF_16LE to 2
            a == 0xfe && b == 0xff -> Charsets.UTF_16BE to 2
            gb18030 -> Charset.forName("GB18030") to 0
            else -> Charsets.UTF_8 to 0
        }
        repeat(bom) { source.read() }
        val decoder = encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val reader = BoundedReader(InputStreamReader(source, decoder)).buffered()
        val title = filename.substringBeforeLast('.').trim().take(256)
            .trimEnd { it.isHighSurrogate() }.ifBlank { "未命名作品" }
        return parse(reader, title, ext == "md" || ext == "markdown")
    }

    /** Limit the decoded stream, including a single unbroken line, before readLine can grow without bound. */
    private class BoundedReader(reader: Reader) : FilterReader(reader) {
        private var remaining = BookArchive.TOTAL
        override fun read(buffer: CharArray, offset: Int, length: Int): Int {
            val read = super.read(buffer, offset, minOf(length, remaining + 1))
            if (read > 0) {
                remaining -= read
                require(remaining >= 0) { "单书最多 800 万字符，请分册导入" }
            }
            return read
        }
    }

    private fun parse(reader: BufferedReader, defaultTitle: String, markdown: Boolean): BookSnapshot {
        var book = defaultTitle
        var volume: String? = null
        var section: String? = null
        var seenTitle = false
        var count = 0
        var fence: String? = null
        val volumes = mutableListOf<VolumeSnapshot>()
        val chapters = mutableListOf<ChapterSnapshot>()
        val text = StringBuilder()
        var hasLine = false

        fun flushChapter() {
            if (section != null || text.isNotBlank()) {
                val title = section ?: if (count == 0 && volume == null) "序章" else "正文"
                // Preserve all text when splitting, including the UTF-16 pair of a supplementary character.
                var start = 0
                var part = 1
                do {
                    var end = minOf(text.length, start + BookArchive.BODY)
                    if (end < text.length) {
                        for (index in end - 1 downTo end - 8_192) {
                            if (text[index] == '\n' || text[index] == '。') {
                                end = index + 1
                                break
                            }
                        }
                        if (text[end - 1].isHighSurrogate()) end--
                    }
                    require(++count <= BookArchive.CHAPTERS) { "单书最多 1 万章，请分册导入" }
                    val name = if (part == 1) title else title.take(240).trimEnd { it.isHighSurrogate() } + "（续 $part）"
                    chapters += ChapterSnapshot(name, text.substring(start, end))
                    start = end
                    part++
                } while (start < text.length)
            }
            section = null
            text.clear()
            hasLine = false
        }

        fun flushVolume() {
            flushChapter()
            if (volume != null || chapters.isNotEmpty()) {
                require(volumes.size < BookArchive.VOLUMES) { "单书最多 1,000 卷，请分册导入" }
                volumes += VolumeSnapshot(volume ?: "正文", chapters.toList())
                chapters.clear()
            }
        }

        while (true) {
            val line = reader.readLine() ?: break
            require('\u0000' !in line) { "请选择文本文件，不支持二进制内容" }
            val short = if (line.length <= 264) line.trim() else ""
            if (markdown && (short.startsWith("```") || short.startsWith("~~~"))) {
                val marker = short.take(3)
                if (fence == null) fence = marker else if (fence == marker) fence = null
            }
            val md = if (markdown && fence == null) headings.matchEntire(short) else null
            val level = md?.groupValues?.get(1)?.length
            val title = md?.groupValues?.get(2)?.trim() ?: short
            if (fence == null && title.length in 1..256) {
                val chinese = chapter.matchEntire(title)?.groupValues?.get(1)
                when {
                    chinese == "卷" || chinese == "部" -> {
                        flushVolume()
                        volume = title
                        continue
                    }
                    chinese != null -> {
                        flushChapter()
                        section = title
                        continue
                    }
                    level == 1 && !seenTitle && count == 0 && text.isBlank() && section == null && volume == null -> {
                        seenTitle = true
                        book = title
                        continue
                    }
                    level == 2 -> {
                        flushVolume()
                        volume = title
                        continue
                    }
                    level == 3 || level == 1 -> {
                        flushChapter()
                        section = title
                        continue
                    }
                }
            }
            if (hasLine) text.append('\n')
            hasLine = true
            text.append(line)
        }
        if (volume == null && section == null && count == 0 && text.isNotBlank()) section = "正文"
        flushVolume()
        require(count > 0) { "文件没有可导入的章节或正文" }
        val size = book.length.toLong() + volumes.sumOf { v ->
            v.title.length + v.chapters.sumOf { it.title.length.toLong() + it.body.length }
        }
        require(size <= BookArchive.TOTAL) { "单书最多 800 万字符，请分册导入" }
        return BookSnapshot(title = book, volumes = volumes)
    }

    /** For sharing/reading, not round-tripping: intentionally excludes prompts, notes and drafts. */
    fun writeText(book: BookSnapshot, output: OutputStream) {
        val writer = output.bufferedWriter(Charsets.UTF_8)
        writer.appendLine(book.title)
        if (book.author.isNotBlank()) writer.appendLine(book.author)
        for (volume in book.volumes) {
            writer.appendLine().appendLine(volume.title)
            for (chapter in volume.chapters) {
                writer.appendLine().appendLine(chapter.title).appendLine()
                writer.appendLine(chapter.body)
            }
        }
        writer.flush()
    }
}
