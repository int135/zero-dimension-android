package com.example.write.novel

import com.example.ourworld.core.data.ApiError
import java.security.MessageDigest

internal const val NOVEL_MAX_MATERIALS = 2_000
internal const val NOVEL_MAX_TEXT = 250_000

enum class NovelSource { CREATIVE, SCENE, CONTACT }

data class NovelMaterial(
    val id: String,
    val seq: Long,
    val source: NovelSource,
    val text: String,
    val place: String = "",
    val conversation: String = "",
    val speaker: String = "",
    val legacy: Boolean = false,
)

data class NovelChapter(
    val id: String,
    val title: String,
    val text: String,
    val after: Long,
    val through: Long,
    val sources: List<NovelOrigin> = emptyList(),
)
data class NovelOrigin(val id: String, val seq: Long, val source: NovelSource)

data class NovelBook(
    val copyId: String,
    val copyName: String,
    val chapters: List<NovelChapter>,
    val materials: List<NovelMaterial>,
    val hasMoreMaterials: Boolean = false,
    val legacy: Boolean = false,
)

data class NovelWindow(
    val copyId: String,
    val after: Long,
    val through: Long,
    val materials: List<NovelMaterial>,
    val token: String,
    val previous: NovelChapter? = null,
)

internal fun novelToken(copyId: String, after: Long, through: Long, material: List<NovelMaterial>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun add(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        digest.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
        digest.update(0)
        digest.update(bytes)
    }
    add(copyId)
    add(after.toString())
    add(through.toString())
    for (line in material) {
        add(line.seq.toString())
        add(line.id)
        add(line.source.name)
        add(line.speaker)
        add(line.place)
        add(line.conversation)
        add(line.text)
        add(if (line.legacy) "1" else "0")
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

internal fun makeNovelWindow(copyId: String, previous: NovelChapter?, cutoff: Long, rows: List<NovelMaterial>): NovelWindow {
    val after = previous?.through ?: 0L
    val tooLarge = rows.size > NOVEL_MAX_MATERIALS || rows.sumOf { it.text.length.toLong() } > NOVEL_MAX_TEXT
    if (tooLarge) throw ApiError(413, "这段素材太长，请将截止点往前移，分成几章。")
    if (cutoff <= after || rows.isEmpty() || rows.last().seq != cutoff) {
        throw ApiError(409, "该消息已成章、撤回或不在这个副本，请重新选择截止消息。")
    }
    check(rows.first().seq > after && rows.zipWithNext().all { (a, b) -> a.seq < b.seq })
    return NovelWindow(copyId, after, cutoff, rows, novelToken(copyId, after, cutoff, rows), previous)
}

internal fun confirmNovelWindow(preview: NovelWindow, current: NovelWindow) {
    if (preview.copyId != current.copyId || preview.after != current.after || preview.through != current.through ||
        preview.token != current.token || preview.token != novelToken(preview.copyId, preview.after, preview.through, preview.materials)
    ) throw ApiError(409, "素材或上一个章节已经改变，请重新预览再保存。")
}
