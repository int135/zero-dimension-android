package com.example.write.workspace

data class Book(
    val id: Long,
    val title: String,
    val author: String,
    val description: String,
    val updatedAt: Long,
    val chapterCount: Int,
    val wordCount: Int,
    val createdAt: Long
)

data class Volume(val id: Long, val bookId: Long, val title: String, val position: Int)

data class Chapter(
    val id: Long,
    val bookId: Long,
    val volumeId: Long,
    val title: String,
    val body: String,
    val position: Int,
    val updatedAt: Long,
    val wordCount: Int,
    val outline: String,
    val finished: Boolean,
    val revision: Long,
    val creativeId: String?
)

data class BookSnapshot(
    val title: String,
    val author: String = "",
    val description: String = "",
    val volumes: List<VolumeSnapshot> = emptyList()
)

data class VolumeSnapshot(val title: String, val chapters: List<ChapterSnapshot> = emptyList())

data class ChapterSnapshot(
    val title: String,
    val body: String = "",
    val outline: String = "",
    val finished: Boolean = false,
    val drafts: List<String> = emptyList()
)

data class PendingDraft(val id: Long, val chapterId: Long, val body: String, val createdAt: Long)
data class ChapterVersion(
    val id: Long, val chapterId: Long, val body: String, val outline: String,
    val finished: Boolean, val savedAt: Long, val revision: Long
)

/** The chapter list never loads entire manuscripts. */
internal data class ChapterRow(
    val id: Long, val volumeId: Long, val title: String, val finished: Boolean,
    val wordCount: Int, val pending: Int, val snippet: String
)
internal data class Contents(val book: Book, val volumes: List<Volume>, val rows: List<ChapterRow>)

class RevisionConflict : IllegalStateException("章节已在别处更新。请先保留你的修改，再载入新版。")

internal object Manuscript {
    const val MAX_TITLE = 256
    const val MAX_BODY = 250_000
    const val MAX_OUTLINE = 20_000
    const val MAX_CHAPTERS = 10_000
    const val MAX_VOLUMES = 1_000

    fun title(value: String): String = value.trim().also {
        require(it.isNotEmpty()) { "标题不能为空" }
        require(it.length <= MAX_TITLE) { "标题最多 256 字符" }
    }

    fun validate(body: String, outline: String) {
        require(body.length <= MAX_BODY) { "单章最多 25 万字符，请拆分章节" }
        require(outline.length <= MAX_OUTLINE) { "本章提纲最多 2 万字符" }
    }

    /** 以非空白 Unicode 码点计字，避免 emoji 的 UTF-16 代理对被计为两字。 */
    fun words(body: String): Int {
        var count = 0
        var offset = 0
        while (offset < body.length) {
            val point = body.codePointAt(offset)
            offset += Character.charCount(point)
            if (!Character.isWhitespace(point) && !Character.isSpaceChar(point)) count++
        }
        return count
    }

    fun insert(body: String, draft: String): String {
        require(draft.isNotBlank()) { "草稿为空" }
        val merged = if (body.isEmpty()) draft else body + when {
            body.endsWith("\n\n") -> ""
            body.endsWith('\n') -> "\n"
            else -> "\n\n"
        } + draft
        validate(merged, "")
        return merged
    }
}
