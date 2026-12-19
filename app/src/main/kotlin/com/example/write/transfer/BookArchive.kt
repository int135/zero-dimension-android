package com.example.write.transfer

import com.example.write.workspace.BookSnapshot
import com.example.write.workspace.ChapterSnapshot
import com.example.write.workspace.VolumeSnapshot
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.CharacterCodingException
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/** One portable book, not a SQLite file. No external IDs, paths, code, model or credentials. */
internal object BookArchive {
    private val magic = "WRTBOOK\n".toByteArray(Charsets.US_ASCII)
    private const val VERSION = 1
    private const val NAME = 256
    private const val NOTES = 20_000
    const val BODY = 250_000
    const val TOTAL = 8_000_000
    const val VOLUMES = 1_000
    const val CHAPTERS = 10_000
    private const val DRAFTS = 20_000

    // Per-field limits alone do not protect against a malicious collection of tiny entries.
    private class Budget {
        var chapters = CHAPTERS
        var drafts = DRAFTS
        var characters = TOTAL

        fun text(value: String, limit: Int, title: Boolean = false): String {
            require(value.length <= limit && value.length <= characters) { "作品超出长度限制，请分册保存" }
            require(!title || value.isNotBlank()) { "书名、卷名和章名不能为空" }
            require('\u0000' !in value) { "不支持包含空字节的文本" }
            characters -= value.length
            return value
        }
    }

    fun hasMagic(input: InputStream): Boolean {
        require(input.markSupported())
        input.mark(magic.size)
        return try {
            magic.all { input.read() == it.toInt() }
        } finally {
            input.reset()
        }
    }

    fun write(book: BookSnapshot, destination: OutputStream) {
        val digest = MessageDigest.getInstance("SHA-256")
        val data = DataOutputStream(DigestOutputStream(destination, digest))
        val budget = Budget()
        fun put(value: String, limit: Int, title: Boolean = false) {
            val bytes = budget.text(value, limit, title).encodeToByteArray(throwOnInvalidSequence = true)
            data.writeInt(bytes.size)
            data.write(bytes)
        }
        data.write(magic)
        data.writeInt(VERSION)
        put(book.title, NAME, true)
        put(book.author, NAME)
        put(book.description, NOTES)
        require(book.volumes.size <= VOLUMES) { "卷数超出限制" }
        data.writeInt(book.volumes.size)
        for (volume in book.volumes) {
            put(volume.title, NAME, true)
            require(volume.chapters.size <= budget.chapters) { "章节数超出限制" }
            budget.chapters -= volume.chapters.size
            data.writeInt(volume.chapters.size)
            for (chapter in volume.chapters) {
                put(chapter.title, NAME, true)
                put(chapter.body, BODY)
                put(chapter.outline, NOTES)
                data.writeBoolean(chapter.finished)
                require(chapter.drafts.size <= budget.drafts) { "草稿数超出限制" }
                budget.drafts -= chapter.drafts.size
                data.writeInt(chapter.drafts.size)
                chapter.drafts.forEach { put(it, BODY) }
            }
        }
        data.flush()
        destination.write(digest.digest())
        destination.flush()
    }

    /** Fully validates the stream before WorkspaceStore is allowed to open a write transaction. */
    fun read(source: InputStream): BookSnapshot = try {
        readChecked(source)
    } catch (_: EOFException) {
        throw IllegalArgumentException("备份文件不完整，请重新导出")
    } catch (_: CharacterCodingException) {
        throw IllegalArgumentException("备份中的文本编码已损坏")
    }

    private fun readChecked(source: InputStream): BookSnapshot {
        val digest = MessageDigest.getInstance("SHA-256")
        val stream = DigestInputStream(source, digest)
        val data = DataInputStream(stream)
        val budget = Budget()
        fun count(limit: Int): Int = data.readInt().also {
            require(it in 0..limit) { "备份结构异常或数量超限" }
        }
        fun get(limit: Int, title: Boolean = false): String {
            // Up to 3 UTF-8 bytes per UTF-16 code unit; check before allocating.
            val size = count(3 * minOf(limit, budget.characters))
            val bytes = ByteArray(size)
            data.readFully(bytes)
            return budget.text(bytes.decodeToString(throwOnInvalidSequence = true), limit, title)
        }
        require(magic.all { data.readByte() == it }) { "不是有效的作品备份" }
        require(data.readInt() == VERSION) { "备份版本不兼容，请使用对应版本恢复" }
        val book = BookSnapshot(
            title = get(NAME, true),
            author = get(NAME),
            description = get(NOTES),
            volumes = List(count(VOLUMES)) {
                VolumeSnapshot(get(NAME, true), List(count(budget.chapters).also { budget.chapters -= it }) {
                    ChapterSnapshot(
                        title = get(NAME, true),
                        body = get(BODY),
                        outline = get(NOTES),
                        finished = when (data.readUnsignedByte()) {
                            0 -> false
                            1 -> true
                            else -> throw IllegalArgumentException("完稿标记异常")
                        },
                        drafts = List(count(budget.drafts).also { budget.drafts -= it }) { get(BODY) },
                    )
                })
            },
        )
        stream.on(false)
        val checksum = ByteArray(32)
        data.readFully(checksum)
        require(data.read() == -1 && MessageDigest.isEqual(checksum, digest.digest())) {
            "备份校验失败，未写入任何内容"
        }
        return book
    }
}
