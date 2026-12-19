package com.example.write.workspace

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

/**
 * Lightweight facade over a process-wide SQLite helper. All public methods are blocking:
 * use Dispatchers.IO. A chapter belongs to exactly one volume; its book is always derived
 * via the volume, never a second foreign key that could become inconsistent on moves.
 */
class WorkspaceStore(context: Context) {
    private val helper = WorkspaceDatabase.obtain(context)
    private val db: SQLiteDatabase get() = helper.writableDatabase

    fun books(): List<Book> = db.rows("$BOOK_SELECT GROUP BY b.id ORDER BY b.updated_at DESC,b.id DESC", read = ::readBook)

    fun book(bookId: Long): Book? =
        db.rows("$BOOK_SELECT WHERE b.id=? GROUP BY b.id", bookId, read = ::readBook).singleOrNull()

    fun volumes(bookId: Long): List<Volume> = db.rows(
        "SELECT id,book_id,title,pos FROM volumes WHERE book_id=? ORDER BY pos,id", bookId
    ) { Volume(it.getLong(0), it.getLong(1), it.getString(2), it.getInt(3)) }

    fun chapters(bookId: Long): List<Chapter> = db.rows(
        "$CHAPTER_SELECT WHERE v.book_id=? ORDER BY v.pos,v.id,c.pos,c.id", bookId, read = ::readChapter
    )

    fun chapterIndex(bookId: Long): List<Chapter> = db.rows(
        """SELECT c.id,v.book_id,c.volume_id,c.title,'',c.pos,c.updated_at,c.words,'',c.finished,c.revision,c.creative_id
           FROM chapters c JOIN volumes v ON c.volume_id=v.id
           WHERE v.book_id=? ORDER BY v.pos,v.id,c.pos,c.id""", bookId, read = ::readChapter
    )

    fun chapter(chapterId: Long): Chapter? = db.rows(
        "$CHAPTER_SELECT WHERE c.id=?", chapterId, read = ::readChapter
    ).singleOrNull()

    fun previousChapter(chapterId: Long): Chapter? = db.rows(
        """$CHAPTER_SELECT
           JOIN chapters cur ON cur.id=? JOIN volumes cv ON cv.id=cur.volume_id AND cv.book_id=v.book_id
           WHERE v.pos<cv.pos OR (v.id=cv.id AND c.pos<cur.pos)
           ORDER BY v.pos DESC,c.pos DESC,c.id DESC LIMIT 1""",
        chapterId, read = ::readChapter
    ).singleOrNull()

    internal fun contents(bookId: Long, query: String): Contents = db.atomic {
        val book = checkNotNull(book(bookId)) { "这本书已不存在" }
        val term = query.trim()
        // instr, not LIKE: %, _ and backslashes in prose must be matched literally.
        val sql = """SELECT c.id,c.volume_id,c.title,c.finished,c.words,
                    (SELECT count(*) FROM drafts d WHERE d.chapter_id=c.id),
                    CASE WHEN ?='' THEN ''
                         WHEN instr(lower(c.body),lower(?))>0 THEN
                         substr(c.body,max(1,instr(lower(c.body),lower(?))-12),48)
                         ELSE substr(c.outline,1,48) END
                  FROM chapters c JOIN volumes v ON c.volume_id=v.id
                  WHERE v.book_id=? AND (?='' OR instr(lower(c.title),lower(?))>0 OR
                         instr(lower(c.body),lower(?))>0 OR instr(lower(c.outline),lower(?))>0
                         OR instr(lower(v.title),lower(?))>0)
                  ORDER BY v.pos,v.id,c.pos,c.id"""
        val rows = rows(sql, term, term, term, bookId, term, term, term, term, term) {
            ChapterRow(it.getLong(0), it.getLong(1), it.getString(2), it.getInt(3) != 0,
                it.getInt(4), it.getInt(5), it.getString(6).replace('\n', ' '))
        }
        Contents(book, volumes(bookId), rows)
    }

    fun createBook(title: String, author: String = "", description: String = ""): Long =
        importBook(BookSnapshot(title, author, description))

    fun updateBook(bookId: Long, title: String, author: String, description: String) {
        val values = bookValues(title, author, description)
        check(db.update("books", values, "id=?", arrayOf(bookId.toString())) == 1) { "这本书已不存在" }
    }

    fun deleteBook(bookId: Long) {
        check(db.delete("books", "id=?", arrayOf(bookId.toString())) == 1) { "这本书已不存在" }
    }

    fun importBook(title: String, chapters: List<Pair<String, String>>): Long =
        importBook(BookSnapshot(title, volumes = listOf(VolumeSnapshot("第一卷", chapters.map {
            ChapterSnapshot(title = it.first, body = it.second)
        }))))

    fun importBook(snapshot: BookSnapshot): Long = db.atomic {
        val volumes = snapshot.volumes.ifEmpty { listOf(VolumeSnapshot("第一卷")) }
        require(volumes.size <= Manuscript.MAX_VOLUMES) { "每本书最多 1000 卷" }
        require(volumes.sumOf { it.chapters.size.toLong() } <= Manuscript.MAX_CHAPTERS) { "每本书最多 10000 章" }
        val values = bookValues(snapshot.title, snapshot.author, snapshot.description)
        values.put("created_at", values.getAsLong("updated_at"))
        val bookId = insertOrThrow("books", null, values)
        volumes.forEachIndexed { v, volume ->
            val volumeId = addVolume(bookId, volume.title, v)
            volume.chapters.forEachIndexed { c, chapter ->
                val id = addChapter(volumeId, chapter, c)
                chapter.drafts.forEach { addDraft(id, it) }
            }
        }
        bookId
    }

    fun exportBook(bookId: Long): BookSnapshot = db.atomic {
        val book = checkNotNull(book(bookId)) { "这本书已不存在" }
        // A user can grow a book well past the backup format's memory budget. Compute
        // the size inside SQLite before allocating any manuscript/draft lists on the heap.
        val textLength = scalar(
            """SELECT length(b.title)+length(b.author)+length(b.description)
               + coalesce((SELECT sum(length(v.title)) FROM volumes v WHERE v.book_id=b.id),0)
               + coalesce((SELECT sum(length(c.title)+length(c.body)+length(c.outline))
                   FROM chapters c JOIN volumes v ON v.id=c.volume_id WHERE v.book_id=b.id),0)
               + coalesce((SELECT sum(length(d.body)) FROM drafts d
                   JOIN chapters c ON c.id=d.chapter_id JOIN volumes v ON v.id=c.volume_id
                   WHERE v.book_id=b.id),0)
               FROM books b WHERE b.id=?""", bookId
        )
        require(textLength <= 8_000_000L) { "单书过大，请分册备份" }
        val draftCount = scalar(
            """SELECT count(*) FROM drafts d JOIN chapters c ON c.id=d.chapter_id
               JOIN volumes v ON v.id=c.volume_id WHERE v.book_id=?""", bookId
        )
        require(draftCount <= 20_000L) { "待采纳草稿过多，请先整理再备份" }
        val drafts = rows(
            """SELECT d.chapter_id,d.body FROM drafts d JOIN chapters c ON c.id=d.chapter_id
               JOIN volumes v ON v.id=c.volume_id WHERE v.book_id=? ORDER BY d.id""", bookId
        ) { it.getLong(0) to it.getString(1) }.groupBy({ it.first }, { it.second })
        val chapters = chapters(bookId).groupBy { it.volumeId }
        BookSnapshot(book.title, book.author, book.description, volumes(bookId).map { volume ->
            VolumeSnapshot(volume.title, chapters[volume.id].orEmpty().map { chapter ->
                ChapterSnapshot(chapter.title, chapter.body, chapter.outline, chapter.finished,
                    drafts[chapter.id].orEmpty())
            })
        })
    }

    fun createVolume(bookId: Long, title: String): Long = db.atomic {
        val pos = scalar("SELECT count(*) FROM volumes WHERE book_id=?", bookId)
        require(pos < Manuscript.MAX_VOLUMES) { "每本书最多 1000 卷" }
        addVolume(bookId, title, pos.toInt()).also { touch(bookId) }
    }

    fun createChapter(volumeId: Long, title: String, body: String = ""): Long = db.atomic {
        val bookId = scalar("SELECT book_id FROM volumes WHERE id=?", volumeId)
        require(scalar(
            "SELECT count(*) FROM chapters c JOIN volumes v ON v.id=c.volume_id WHERE v.book_id=?", bookId
        ) < Manuscript.MAX_CHAPTERS) { "每本书最多 10000 章" }
        val pos = scalar("SELECT count(*) FROM chapters WHERE volume_id=?", volumeId)
        addChapter(volumeId, ChapterSnapshot(title, body), pos.toInt()).also { touch(bookId) }
    }

    fun recoverCopy(chapterId: Long, body: String, outline: String, finished: Boolean): Long = db.atomic {
        val current = checkNotNull(chapter(chapterId)) { "原章节不存在，请复制保留你的文本" }
        val signature = " · 恢复稿"
        val title = current.title.take(Manuscript.MAX_TITLE - signature.length) + signature
        require(scalar(
            "SELECT count(*) FROM chapters c JOIN volumes v ON v.id=c.volume_id WHERE v.book_id=?", current.bookId
        ) < Manuscript.MAX_CHAPTERS) { "每本书最多 10000 章" }
        val pos = scalar("SELECT count(*) FROM chapters WHERE volume_id=?", current.volumeId)
        addChapter(current.volumeId, ChapterSnapshot(title, body, outline, finished), pos.toInt())
            .also { touch(current.bookId) }
    }

    fun renameVolume(volumeId: Long, title: String) = db.atomic {
        val bookId = scalar("SELECT book_id FROM volumes WHERE id=?", volumeId)
        execSQL("UPDATE volumes SET title=? WHERE id=?", arrayOf<Any>(Manuscript.title(title), volumeId))
        touch(bookId)
    }

    fun renameChapter(chapterId: Long, title: String) = db.atomic {
        val bookId = chapterBook(chapterId)
        execSQL("UPDATE chapters SET title=?,updated_at=? WHERE id=?",
            arrayOf<Any>(Manuscript.title(title), System.currentTimeMillis(), chapterId))
        touch(bookId)
    }

    /** Moves accept a zero-based destination index, not a delta. */
    fun moveVolume(volumeId: Long, index: Int) = db.atomic {
        val bookId = scalar("SELECT book_id FROM volumes WHERE id=?", volumeId)
        val count = scalar("SELECT count(*) FROM volumes WHERE book_id=?", bookId).toInt()
        val current = scalar("SELECT pos FROM volumes WHERE id=?", volumeId).toInt()
        val target = index.coerceIn(0, count - 1)
        if (target == current) return@atomic
        execSQL("UPDATE volumes SET pos=pos-1 WHERE book_id=? AND pos>?", arrayOf<Any>(bookId, current))
        execSQL("UPDATE volumes SET pos=pos+1 WHERE book_id=? AND pos>=?", arrayOf<Any>(bookId, target))
        execSQL("UPDATE volumes SET pos=? WHERE id=?", arrayOf<Any>(target, volumeId))
        touch(bookId)
    }

    fun moveChapter(chapterId: Long, toVolumeId: Long, index: Int = Int.MAX_VALUE) = db.atomic {
        val bookId = chapterBook(chapterId)
        require(bookId == scalar("SELECT book_id FROM volumes WHERE id=?", toVolumeId)) { "不能跨书移动章节" }
        val (from, current) = rows("SELECT volume_id,pos FROM chapters WHERE id=?", chapterId) {
            it.getLong(0) to it.getInt(1)
        }.single()
        val count = scalar("SELECT count(*) FROM chapters WHERE volume_id=? AND id<>?", toVolumeId, chapterId)
        val target = index.coerceIn(0, count.toInt())
        if (from == toVolumeId && target == current) return@atomic
        execSQL("UPDATE chapters SET pos=pos-1 WHERE volume_id=? AND pos>?", arrayOf<Any>(from, current))
        execSQL("UPDATE chapters SET pos=pos+1 WHERE volume_id=? AND pos>=?", arrayOf<Any>(toVolumeId, target))
        execSQL("UPDATE chapters SET pos=?,volume_id=? WHERE id=?", arrayOf<Any>(target, toVolumeId, chapterId))
        touch(bookId)
    }

    fun deleteVolume(volumeId: Long) = db.atomic {
        val bookId = scalar("SELECT book_id FROM volumes WHERE id=?", volumeId)
        require(scalar("SELECT count(*) FROM volumes WHERE book_id=?", bookId) > 1) { "书中至少保留一卷" }
        require(scalar("SELECT count(*) FROM chapters WHERE volume_id=?", volumeId) == 0L) { "请先移走卷内章节" }
        val pos = scalar("SELECT pos FROM volumes WHERE id=?", volumeId)
        execSQL("DELETE FROM volumes WHERE id=?", arrayOf(volumeId))
        execSQL("UPDATE volumes SET pos=pos-1 WHERE book_id=? AND pos>?", arrayOf(bookId, pos))
        touch(bookId)
    }

    fun deleteChapter(chapterId: Long) = db.atomic {
        val bookId = chapterBook(chapterId)
        val (volumeId, pos) = rows("SELECT volume_id,pos FROM chapters WHERE id=?", chapterId) {
            it.getLong(0) to it.getInt(1)
        }.single()
        execSQL("DELETE FROM chapters WHERE id=?", arrayOf(chapterId))
        execSQL("UPDATE chapters SET pos=pos-1 WHERE volume_id=? AND pos>?", arrayOf<Any>(volumeId, pos))
        touch(bookId)
    }

    fun linkCreative(chapterId: Long, creativeId: String?) = db.atomic {
        val bookId = chapterBook(chapterId)
        val values = ContentValues().apply { put("creative_id", creativeId) }
        update("chapters", values, "id=?", arrayOf(chapterId.toString()))
        touch(bookId)
    }

    /** Incoming text remains a separate item even when the originating chapter has changed. */
    fun offerDraft(chapterId: Long, text: String, creativeId: String? = null): Long = db.atomic {
        val bookId = chapterBook(chapterId)
        val id = addDraft(chapterId, text)
        if (creativeId != null) {
            execSQL("UPDATE chapters SET creative_id=? WHERE id=?", arrayOf<Any>(creativeId, chapterId))
        }
        touch(bookId)
        id
    }

    // Recheck the live chapter when offering the generated suffix. The original body is never replaced.
    internal fun offerContinuation(chapterId: Long, text: String, copy: String, revision: Long): Long = db.atomic {
        val current = chapter(chapterId)
        if (current == null || current.revision != revision || current.creativeId != copy) {
            throw com.example.ourworld.feature.ai.StoryIssue("章节已变化，未写入；续写预览仍保留。")
        }
        val id = addDraft(chapterId, text)
        touch(current.bookId)
        id
    }

    fun drafts(chapterId: Long): List<PendingDraft> = db.rows(
        "SELECT id,chapter_id,body,created_at FROM drafts WHERE chapter_id=? ORDER BY id DESC", chapterId
    ) { PendingDraft(it.getLong(0), it.getLong(1), it.getString(2), it.getLong(3)) }

    fun discardDraft(chapterId: Long, draftId: Long) {
        check(db.delete("drafts", "id=? AND chapter_id=?", arrayOf(draftId.toString(), chapterId.toString())) == 1) {
            "草稿已被处理"
        }
    }

    fun acceptDraft(chapterId: Long, draftId: Long, expectedRevision: Long): Chapter = db.atomic {
        val original = checkedChapter(chapterId, expectedRevision)
        val text = checkNotNull(rows("SELECT body FROM drafts WHERE id=? AND chapter_id=?", draftId, chapterId) {
            it.getString(0)
        }.singleOrNull()) { "草稿已被处理" }
        val updated = persist(original, Manuscript.insert(original.body, text), original.outline, false, true)
        discardDraft(chapterId, draftId)
        updated
    }

    fun versions(chapterId: Long): List<ChapterVersion> = db.rows(
        """SELECT id,chapter_id,body,outline,finished,saved_at,revision
           FROM versions WHERE chapter_id=? ORDER BY id DESC LIMIT 20""", chapterId, read = ::readVersion
    )

    fun restoreVersion(chapterId: Long, versionId: Long, expectedRevision: Long): Chapter = db.atomic {
        val original = checkedChapter(chapterId, expectedRevision)
        val target = checkNotNull(rows(
            """SELECT id,chapter_id,body,outline,finished,saved_at,revision
               FROM versions WHERE id=? AND chapter_id=?""", versionId, chapterId, read = ::readVersion
        ).singleOrNull()) { "历史版本已不存在" }
        persist(original, target.body, target.outline, target.finished, true)
    }

    /** Compare-and-swap: a lagging writer must not replace a newer manuscript. */
    fun saveChapter(
        chapterId: Long, expectedRevision: Long, body: String, outline: String, finished: Boolean,
        checkpoint: Boolean = true
    ): Chapter = db.atomic {
        persist(checkedChapter(chapterId, expectedRevision), body, outline, finished, checkpoint)
    }

    private fun checkedChapter(id: Long, expected: Long): Chapter {
        val current = checkNotNull(chapter(id)) { "章节已不存在" }
        if (current.revision != expected) throw RevisionConflict()
        return current
    }

    private fun SQLiteDatabase.persist(
        old: Chapter, body: String, outline: String, finished: Boolean, checkpoint: Boolean
    ): Chapter {
        Manuscript.validate(body, outline)
        if (old.body == body && old.outline == outline && old.finished == finished) return old
        if (checkpoint) {
            execSQL(
                """INSERT INTO versions(chapter_id,body,outline,finished,saved_at,revision)
                   SELECT id,body,outline,finished,updated_at,revision FROM chapters WHERE id=?""",
                arrayOf(old.id)
            )
            execSQL(
                """DELETE FROM versions WHERE chapter_id=? AND id NOT IN
                   (SELECT id FROM versions WHERE chapter_id=? ORDER BY id DESC LIMIT 20)""",
                arrayOf(old.id, old.id)
            )
        }
        val now = System.currentTimeMillis()
        val count = Manuscript.words(body)
        val values = ContentValues().apply {
            put("body", body)
            put("outline", outline)
            put("finished", finished)
            put("updated_at", now)
            put("words", count)
            put("revision", old.revision + 1)
        }
        if (update("chapters", values, "id=? AND revision=?",
                arrayOf(old.id.toString(), old.revision.toString())) != 1) throw RevisionConflict()
        touch(old.bookId)
        return old.copy(body = body, outline = outline, finished = finished, updatedAt = now,
            wordCount = count, revision = old.revision + 1)
    }

    private fun bookValues(title: String, author: String, description: String): ContentValues {
        require(author.length <= 256) { "作者最多 256 字符" }
        require(description.length <= 20_000) { "简介最多 2 万字符" }
        return ContentValues().apply {
            put("title", Manuscript.title(title))
            put("author", author.trim())
            put("description", description)
            put("updated_at", System.currentTimeMillis())
        }
    }

    private fun SQLiteDatabase.addVolume(bookId: Long, title: String, pos: Int) =
        insertOrThrow("volumes", null, ContentValues().apply {
            put("book_id", bookId)
            put("title", Manuscript.title(title))
            put("pos", pos)
        })

    private fun SQLiteDatabase.addChapter(volumeId: Long, chapter: ChapterSnapshot, pos: Int): Long {
        Manuscript.validate(chapter.body, chapter.outline)
        return insertOrThrow("chapters", null, ContentValues().apply {
            put("volume_id", volumeId)
            put("title", Manuscript.title(chapter.title))
            put("body", chapter.body)
            put("outline", chapter.outline)
            put("finished", chapter.finished)
            put("pos", pos)
            put("updated_at", System.currentTimeMillis())
            put("words", Manuscript.words(chapter.body))
        })
    }

    private fun SQLiteDatabase.addDraft(chapterId: Long, text: String): Long {
        require(text.isNotBlank()) { "不能保存空白草稿" }
        Manuscript.validate(text, "")
        return insertOrThrow("drafts", null, ContentValues().apply {
            put("chapter_id", chapterId)
            put("body", text)
            put("created_at", System.currentTimeMillis())
        })
    }

    private companion object {
        const val BOOK_SELECT = """SELECT b.id,b.title,b.author,b.description,b.updated_at,
            count(c.id),coalesce(sum(c.words),0),b.created_at
            FROM books b LEFT JOIN volumes v ON b.id=v.book_id LEFT JOIN chapters c ON v.id=c.volume_id"""
        const val CHAPTER_SELECT = """SELECT c.id,v.book_id,c.volume_id,c.title,c.body,c.pos,
            c.updated_at,c.words,c.outline,c.finished,c.revision,c.creative_id
            FROM chapters c JOIN volumes v ON c.volume_id=v.id"""

        fun readBook(c: Cursor) = Book(c.getLong(0), c.getString(1), c.getString(2), c.getString(3),
            c.getLong(4), c.getInt(5), c.getInt(6), c.getLong(7))

        fun readChapter(c: Cursor) = Chapter(c.getLong(0), c.getLong(1), c.getLong(2), c.getString(3),
            c.getString(4), c.getInt(5), c.getLong(6), c.getInt(7), c.getString(8), c.getInt(9) != 0,
            c.getLong(10), c.getString(11))

        fun readVersion(c: Cursor) = ChapterVersion(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3),
            c.getInt(4) != 0, c.getLong(5), c.getLong(6))
    }
}


