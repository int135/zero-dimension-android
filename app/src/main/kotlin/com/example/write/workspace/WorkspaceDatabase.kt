package com.example.write.workspace

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

internal class WorkspaceDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context, "manuscripts.sqlite", null, 1) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        SCHEMA.forEach { db.execSQL(it) }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Never drop a user's manuscript on an unsupported upgrade.
        error("暂不支持将稿件库从 $oldVersion 升级到 $newVersion，原稿已保留。")
    }

    companion object {
        @Volatile private var instance: WorkspaceDatabase? = null

        fun obtain(context: Context): WorkspaceDatabase = instance ?: synchronized(this) {
            instance ?: WorkspaceDatabase(context.applicationContext).also {
                it.setWriteAheadLoggingEnabled(true)
                instance = it
            }
        }

        private val SCHEMA = listOf(
            """CREATE TABLE books(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL, author TEXT NOT NULL, description TEXT NOT NULL,
                created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)""",
            """CREATE TABLE volumes(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                book_id INTEGER NOT NULL REFERENCES books(id) ON DELETE CASCADE,
                title TEXT NOT NULL, pos INTEGER NOT NULL)""",
            """CREATE TABLE chapters(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                volume_id INTEGER NOT NULL REFERENCES volumes(id) ON DELETE CASCADE,
                title TEXT NOT NULL, body TEXT NOT NULL, outline TEXT NOT NULL,
                finished INTEGER NOT NULL DEFAULT 0 CHECK(finished IN (0,1)),
                pos INTEGER NOT NULL, updated_at INTEGER NOT NULL, words INTEGER NOT NULL,
                revision INTEGER NOT NULL DEFAULT 0, creative_id TEXT)""",
            """CREATE TABLE drafts(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                chapter_id INTEGER NOT NULL REFERENCES chapters(id) ON DELETE CASCADE,
                body TEXT NOT NULL, created_at INTEGER NOT NULL)""",
            """CREATE TABLE versions(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                chapter_id INTEGER NOT NULL REFERENCES chapters(id) ON DELETE CASCADE,
                body TEXT NOT NULL, outline TEXT NOT NULL, finished INTEGER NOT NULL,
                saved_at INTEGER NOT NULL, revision INTEGER NOT NULL)""",
            """CREATE INDEX ix_volumes_book ON volumes(book_id, pos, id)""",
            """CREATE INDEX ix_chapters_volume ON chapters(volume_id, pos, id)""",
            """CREATE INDEX ix_drafts_chapter ON drafts(chapter_id, id)""",
            """CREATE INDEX ix_versions_chapter ON versions(chapter_id, id)"""
        )
    }
}

internal inline fun <T> SQLiteDatabase.atomic(block: SQLiteDatabase.() -> T): T {
    beginTransactionNonExclusive()
    try {
        val result = block()
        setTransactionSuccessful()
        return result
    } finally {
        endTransaction()
    }
}

internal inline fun <T> SQLiteDatabase.rows(
    sql: String,
    vararg args: Any,
    read: (Cursor) -> T
): List<T> {
    val results = ArrayList<T>()
    rawQuery(sql, Array(args.size) { args[it].toString() }).use { cursor ->
        while (cursor.moveToNext()) results.add(read(cursor))
    }
    return results
}

internal fun SQLiteDatabase.scalar(sql: String, vararg args: Any): Long =
    checkNotNull(rows(sql, *args) { it.getLong(0) }.singleOrNull()) { "条目已不存在，请刷新目录" }

internal fun SQLiteDatabase.touch(bookId: Long) =
    execSQL("UPDATE books SET updated_at=? WHERE id=?", arrayOf(System.currentTimeMillis(), bookId))

internal fun SQLiteDatabase.chapterBook(chapterId: Long): Long = scalar(
    "SELECT v.book_id FROM chapters c JOIN volumes v ON c.volume_id=v.id WHERE c.id=?",
    chapterId
)
