package com.example.write.novel

import android.content.Context
import com.example.ourworld.feature.ai.activeCreativeCopy
import android.database.sqlite.SQLiteDatabase
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.CreativeStore
import com.example.ourworld.feature.ai.queryList
import com.example.ourworld.feature.ai.values
import com.example.write.world.excerpt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal class NovelRepository(private val store: CreativeStore) {
    constructor(context: Context) : this(CreativeStore.get(context))

    suspend fun load(copyId: String? = null): NovelBook = access {
        val selected = copyId ?: activeCreativeCopy()?.id ?: throw ApiError(404, "还没有创作副本。")
        val title = copyTitle(selected)
        val chapters = chapters(selected)
        val after = chapters.lastOrNull()?.through ?: 0L
        val candidate = materials(selected, after, Long.MAX_VALUE, snippets = true)
        val visible = candidate.take(NOVEL_MAX_MATERIALS)
        NovelBook(selected, title, chapters, visible, candidate.size > visible.size, visible.any { it.legacy })
    }

    suspend fun materialThrough(copyId: String, source: NovelSource, sourceId: String): Long = access {
        sourceCutoff(copyId, source, sourceId)
    }

    suspend fun windowFor(copyId: String, source: NovelSource, sourceId: String): NovelWindow = access {
        snapshot(copyId, sourceCutoff(copyId, source, sourceId))
    }

    suspend fun window(copyId: String, through: Long): NovelWindow = access { snapshot(copyId, through) }

    suspend fun save(window: NovelWindow, title: String, text: String): NovelChapter = access {
        val heading = title.trim()
        if (heading.isBlank() || heading.length > 80 || heading.any { it.isISOControl() }) {
            throw ApiError(400, "请填写 1–80 字的章节名称。")
        }
        if (text.isBlank() || text.length > 60_000) throw ApiError(400, "章节正文需为 1–60,000 字。")
        val current = snapshot(window.copyId, window.through)
        confirmNovelWindow(window, current)
        val sources = current.materials.map { NovelOrigin(it.id, it.seq, it.source) }
        val chapter = NovelChapter(UUID.randomUUID().toString(), heading, text, current.after, current.through, sources)
        val provenance = JSONArray()
        for (source in sources) provenance.put(JSONObject().put("id", source.id).put("seq", source.seq)
            .put("source", source.source.name))
        insertOrThrow("novel_chapters", null, values("id" to chapter.id, "copy_id" to window.copyId,
            "title" to chapter.title, "body" to chapter.text, "after_seq" to chapter.after, "through_seq" to chapter.through,
            "source_token" to current.token, "sources" to provenance.toString()))
        chapter
    }

    private fun SQLiteDatabase.copyTitle(id: String) =
        queryList("SELECT name FROM copies WHERE id=?", arrayOf(id)) { getString(0) }.singleOrNull()
            ?: throw ApiError(404, "这个创作副本已不存在。")

    private fun SQLiteDatabase.sourceCutoff(copyId: String, source: NovelSource, sourceId: String): Long {
        val items: List<Long> = when (source) {
            NovelSource.CREATIVE -> queryList("""SELECT n.seq FROM novel_material_order n
                JOIN messages m ON m.id=CAST(n.origin_id AS INTEGER)
                JOIN threads t ON t.id=m.thread_id AND t.copy_id=n.copy_id
                WHERE n.copy_id=? AND n.source=0 AND n.origin_id=? AND m.complete=1""",
                arrayOf(copyId, sourceId)) { getLong(0) }
            NovelSource.CONTACT -> {
                val turn = sourceId.substringBefore(':').toLongOrNull()
                val part = sourceId.substringAfter(':', "1").toIntOrNull()
                if (turn == null || part == null || part !in 0..1) emptyList()
                else queryList("""SELECT n.seq FROM novel_material_order n JOIN contact_turns d
                    ON d.copy_id=n.copy_id AND d.seq=CAST(n.origin_id AS INTEGER)
                    WHERE n.copy_id=? AND n.source=2 AND n.origin_id=? AND n.part=?""",
                    arrayOf(copyId, turn.toString(), part.toString())) { getLong(0) }
            }
            NovelSource.SCENE -> {
                val raw = sourceId.substringBefore(':')
                val part = sourceId.substringAfter(':', "").toIntOrNull()
                if (sourceId.contains(':') && (part == null || part !in 0..2)) emptyList()
                else queryList("""SELECT n.seq FROM novel_material_order n
                    JOIN scene_events e ON e.copy_id=n.copy_id AND e.tick=n.event_tick
                    WHERE n.copy_id=? AND n.source=1 AND n.origin_id=? AND e.rewound=0 AND e.turn IS NOT NULL
                    AND (?='*' OR n.part=CAST(? AS INTEGER))
                    ORDER BY n.seq DESC LIMIT 1""",
                    arrayOf(copyId, raw, part?.toString() ?: "*", part?.toString() ?: "*")) { getLong(0) }
            }
        }
        val through = items.singleOrNull()
            ?: throw ApiError(404, "这条消息尚未完整保存，或已撤回。")
        val last = queryList("SELECT MAX(through_seq) FROM novel_chapters WHERE copy_id=?", arrayOf(copyId)) { getLong(0) }.single()
        if (through <= last) throw ApiError(409, "这条消息已收入章节，请选更晚的消息。")
        return through
    }

    private fun SQLiteDatabase.snapshot(copyId: String, through: Long): NovelWindow {
        copyTitle(copyId)
        val previous = chapters(copyId, lastOnly = true).firstOrNull()
        if (through <= (previous?.through ?: 0L)) throw ApiError(409, "这个截止点已成章，请重新选择。")
        return makeNovelWindow(copyId, previous, through, materials(copyId, previous?.through ?: 0L, through, snippets = false))
    }

    private fun SQLiteDatabase.chapters(copyId: String, lastOnly: Boolean = false): List<NovelChapter> =
        queryList("""SELECT id,title,body,after_seq,through_seq,sources FROM novel_chapters
            WHERE copy_id=? ORDER BY through_seq ${if (lastOnly) "DESC LIMIT 1" else "ASC"}""", arrayOf(copyId)) {
            val data = JSONArray(getString(5))
            val origins = List(data.length()) { index ->
                val row = data.getJSONObject(index)
                NovelOrigin(row.getString("id"), row.getLong("seq"), NovelSource.valueOf(row.getString("source")))
            }
            NovelChapter(getString(0), getString(1), getString(2), getLong(3), getLong(4), origins)
        }

    private fun SQLiteDatabase.materials(
        copyId: String, after: Long, through: Long, snippets: Boolean,
    ): List<NovelMaterial> = buildList {
        val text = if (snippets) "substr(m.body,1,601)" else "substr(m.body,1,${NOVEL_MAX_TEXT + 1})"
        val args = arrayOf(copyId, after.toString(), through.toString())
        val contactLimit = if (snippets) 601 else NOVEL_MAX_TEXT + 1
        rawQuery("""SELECT n.seq,n.source,n.origin_id,n.part,n.legacy,$text,m.role,'',t.title
                FROM novel_material_order n
                JOIN messages m ON m.id=CAST(n.origin_id AS INTEGER)
                JOIN threads t ON t.id=m.thread_id AND t.copy_id=n.copy_id
                WHERE n.copy_id=? AND n.seq>? AND n.seq<=? AND n.source=0 AND m.complete=1
            UNION ALL
            SELECT n.seq,n.source,n.origin_id,n.part,n.legacy,e.turn,'',e.place,COALESCE(s.title,'会话')
                FROM novel_material_order n
                JOIN scene_events e ON e.copy_id=n.copy_id AND e.tick=n.event_tick
                LEFT JOIN scene_conversations s ON s.copy_id=e.copy_id AND s.id=e.conversation_id
                WHERE n.copy_id=? AND n.seq>? AND n.seq<=? AND n.source=1 AND e.rewound=0 AND e.turn IS NOT NULL
            UNION ALL
            SELECT n.seq,n.source,n.origin_id,n.part,n.legacy,
                substr(CASE n.part WHEN 0 THEN d.user_text ELSE d.reply END,1,$contactLimit),
                CASE n.part WHEN 0 THEN '玩家' ELSE d.role_name END,'',d.role_name
                FROM novel_material_order n JOIN contact_turns d ON d.copy_id=n.copy_id AND d.seq=CAST(n.origin_id AS INTEGER)
                WHERE n.copy_id=? AND n.seq>? AND n.seq<=? AND n.source=2 AND n.part IN (0,1)
            ORDER BY 1 LIMIT ${NOVEL_MAX_MATERIALS + 1}""", args + args + args).use { rows ->
            var total = 0L
            while (rows.moveToNext()) {
                val seq = rows.getLong(0)
                val id = rows.getString(2)
                val legacy = rows.getInt(4) != 0
                val body = rows.getString(5)
                val role = rows.getString(6)
                val place = rows.getString(7)
                val title = rows.getString(8)
                val material = if (rows.getInt(1) == 0) {
                    NovelMaterial(id, seq, NovelSource.CREATIVE, body, place, title, if (role == "user") "作者" else "AI 创作", legacy)
                } else if (rows.getInt(1) == 2) {
                    NovelMaterial("$id:${rows.getInt(3)}", seq, NovelSource.CONTACT, body, conversation = "与${title}私聊", speaker = role, legacy = legacy)
                } else {
                    val turn = JSONObject(body)
                    check(turn.getString("id") == id)
                    val part = rows.getInt(3)
                    val reply = if (part == 0) null else checkNotNull(com.example.write.world.sceneReplyAtPart(turn, part))
                    NovelMaterial("$id:$part", seq, NovelSource.SCENE, reply?.getString("text") ?: turn.getString("words"),
                        place, title, reply?.getString("name") ?: "玩家", legacy)
                }
                if (snippets) add(material.copy(text = material.text.excerpt(600)))
                else {
                    total += material.text.length
                    if (total > NOVEL_MAX_TEXT) throw ApiError(413, "这段素材太长，请将截止点往前移，分成几章。")
                    add(material)
                }
            }
        }
    }

    private suspend fun <T> access(action: SQLiteDatabase.() -> T): T = withContext(Dispatchers.IO) {
        try {
            val db = store.writableDatabase
            db.beginTransactionNonExclusive()
            try {
                val result = db.action()
                db.setTransactionSuccessful()
                result
            } finally {
                db.endTransaction()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            throw e
        } catch (_: Exception) {
            throw ApiError(500, "小说章节暂时无法读写，请检查本机存储后重试。")
        }
    }
}
