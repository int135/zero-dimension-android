package com.example.write.reader

/** No Android dependencies: the index stays small even when a book is several MB. */
internal data class Section(val id: Long, val title: String, val volume: String, val wordCount: Int)

internal data class ReadingSpot(
    val chapter: Long,
    val ordinal: Int,
    val start: Int = -1, // -1 denotes the heading. Other values are UTF-16 offsets into the body.
    val pixels: Int = 0,
    val percent: Int = 0,
    val viewed: Long = 0L,
)

internal data class Passage(val start: Int, val text: String, val paragraphEnd: Boolean)

internal class ReadingPlan(val sections: List<Section>) {
    private val byId = sections.indices.associateBy { sections[it].id }
    private val wordsBefore = LongArray(sections.size + 1).also { offsets ->
        sections.forEachIndexed { i, s -> offsets[i + 1] = offsets[i] + s.wordCount.coerceAtLeast(1) }
    }

    fun indexOf(chapter: Long): Int? = byId[chapter]

    /** A TOC jump is explicit. A deleted chapter instead falls back to its former ordinal. */
    fun locate(chapter: Long?, saved: ReadingSpot?): ReadingSpot? {
        if (sections.isEmpty()) return null
        chapter?.let { id -> byId[id]?.let { return ReadingSpot(id, it) } }
        if (saved != null) {
            byId[saved.chapter]?.let { return saved.copy(ordinal = it, pixels = saved.pixels.coerceAtLeast(0)) }
        }
        val i = (saved?.ordinal ?: 0).coerceIn(sections.indices)
        return ReadingSpot(sections[i].id, i)
    }

    /** Use actual chapter weights rather than counting a two-line preface as half a novel. */
    fun percent(ordinal: Int, start: Int, length: Int, done: Boolean): Int {
        if (ordinal !in sections.indices) return 0
        if (done && ordinal == sections.lastIndex) return 100
        val ratio = start.coerceIn(0, length.coerceAtLeast(0)).toDouble() / length.coerceAtLeast(1)
        val offset = wordsBefore[ordinal] + (wordsBefore[ordinal + 1] - wordsBefore[ordinal]) * ratio
        return (offset * 100 / wordsBefore.last()).toInt().coerceIn(0, 99)
    }

    fun window(first: Int, last: Int): IntRange {
        if (sections.isEmpty()) return IntRange.EMPTY
        return (first - 1).coerceAtLeast(0)..(last + 1).coerceAtMost(sections.lastIndex)
    }
}

/**
 * A LazyColumn item should not be a whole novel. Bound unusually long unwrapped paragraphs
 * at a sentence/word boundary where possible. Never break a surrogate pair or alter the stored text.
 */
internal fun splitPassages(body: String): List<Passage> = buildList {
    val breaks = charArrayOf('\n', '\r')
    var cursor = 0
    while (cursor < body.length) {
        val newline = body.indexOfAny(breaks, cursor)
        val end = if (newline == -1) body.length else newline
        if (end > cursor && body.substring(cursor, end).isNotBlank()) {
            while (cursor < end) {
                var next = minOf(end, cursor + 320)
                if (next < end) {
                    val breakAt = (next - 1 downTo cursor + 214).firstOrNull {
                        body[it] in "。！？，、；…,.!?; \t"
                    }
                    if (breakAt != null) next = breakAt + 1
                    if (body[next].isLowSurrogate() && body[next - 1].isHighSurrogate()) next--
                }
                add(Passage(cursor, body.substring(cursor, next), next == end))
                cursor = next
            }
        }
        cursor = end + 1
    }
}

internal fun List<Passage>.indexAt(offset: Int): Int {
    if (offset < 0 || isEmpty()) return -1
    val i = binarySearchBy(offset) { it.start }
    return if (i >= 0) i else (-i - 2).coerceAtLeast(0)
}

// When an adjacent chapter has thousands of rows, LazyColumn's nearby key lookup alone
// cannot always preserve the viewport. Compute an explicit index shift on prepend/removal.
internal fun shiftedRow(first: Int, oldPrefix: Int, newPrefix: Int): Int =
    (first - oldPrefix).coerceAtLeast(0) + newPrefix

internal data class ReaderStyle(
    val size: Int = 19, val leading: Int = 18, val paper: Int = 0, val serif: Boolean = true,
) {
    fun checked() = copy(size = size.coerceIn(14, 32), leading = leading.coerceIn(13, 23), paper = paper.coerceIn(0, 2))
}

internal data class Pin(val chapter: Long, val start: Int) {
    fun encode() = "$chapter:$start"
    companion object {
        fun decode(value: String): Pin? {
            val id = value.substringBefore(':').toLongOrNull() ?: return null
            val start = value.substringAfter(':', "").toIntOrNull() ?: return null
            return if (id > 0 && start >= -1) Pin(id, start) else null
        }
    }
}
