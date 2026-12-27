package com.example.write.contacts

import android.database.sqlite.SQLiteDatabase
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.CreativeStore
import com.example.ourworld.feature.ai.estimateCreativeTokens
import com.example.ourworld.feature.ai.fitCreativeText
import com.example.ourworld.feature.ai.playerRoleFor
import com.example.ourworld.feature.ai.queryList
import com.example.ourworld.feature.ai.values
import org.json.JSONArray
import org.json.JSONObject

/** v21 -> v22: no rewriting, importing, or inferring DMs from pre-existing manuscripts. */
internal fun createContactTables(db: SQLiteDatabase) {
    db.execSQL("CREATE UNIQUE INDEX contact_owner_key ON creative_characters(copy_id,id)")
    db.execSQL("""CREATE TABLE contact_drafts(
        copy_id TEXT NOT NULL, character_id TEXT NOT NULL, body TEXT NOT NULL,
        PRIMARY KEY(copy_id,character_id),
        FOREIGN KEY(copy_id,character_id) REFERENCES creative_characters(copy_id,id) ON DELETE CASCADE
    )""")
    db.execSQL("""CREATE TABLE contact_turns(
        seq INTEGER PRIMARY KEY AUTOINCREMENT,
        copy_id TEXT NOT NULL, character_id TEXT NOT NULL, request_id TEXT NOT NULL,
        role_name TEXT NOT NULL, user_text TEXT NOT NULL, reply TEXT NOT NULL,
        UNIQUE(copy_id,character_id,request_id),
        FOREIGN KEY(copy_id,character_id) REFERENCES creative_characters(copy_id,id) ON DELETE CASCADE
    )""")
    db.execSQL("CREATE INDEX contact_turns_chat ON contact_turns(copy_id,character_id,seq)")
    db.execSQL("""CREATE TRIGGER contact_material_cleanup AFTER DELETE ON contact_turns BEGIN
        DELETE FROM novel_material_order WHERE copy_id=OLD.copy_id AND source=2 AND origin_id=CAST(OLD.seq AS TEXT);
    END""")
}

// Persist only request IDs so a delivery retry cannot restore a withdrawn turn.
internal fun createContactDeletionTables(db: SQLiteDatabase) {
    db.execSQL("""CREATE TABLE contact_deleted_requests(
        copy_id TEXT NOT NULL, character_id TEXT NOT NULL, request_id TEXT NOT NULL,
        PRIMARY KEY(copy_id,character_id,request_id),
        FOREIGN KEY(copy_id,character_id) REFERENCES creative_characters(copy_id,id) ON DELETE CASCADE
    )""")
    db.execSQL("""CREATE TABLE contact_history_revision(
        copy_id TEXT PRIMARY KEY REFERENCES copies(id) ON DELETE CASCADE,
        revision INTEGER NOT NULL DEFAULT 0
    )""")
}

internal fun SQLiteDatabase.contactDeletionRevision(copy: String): Long =
    if (version < 29) 0L else queryList(
        "SELECT revision FROM contact_history_revision WHERE copy_id=?", arrayOf(copy)
    ) { getLong(0) }.singleOrNull() ?: 0L

internal fun SQLiteDatabase.requireActiveContactRequest(key: ContactKey, request: String) {
    if (version >= 29 && queryList(
        "SELECT 1 FROM contact_deleted_requests WHERE copy_id=? AND character_id=? AND request_id=?",
        arrayOf(key.copy, key.role, request)
    ) { 1 }.isNotEmpty()) throw ApiError(409, "该回合已撤回，请重新编辑消息后发送。")
}

internal class ContactDatabase(
    private val database: () -> SQLiteDatabase,
    private val overview: (SQLiteDatabase, String) -> String,
) : ContactStorage {
    constructor(store: CreativeStore) : this({ store.writableDatabase }, store::mainlineContext)

    override fun copies() = database().queryList("SELECT id,name FROM copies ORDER BY rowid") {
        ContactCopy(getString(0), getString(1))
    }

    override fun characters(copy: String): List<ContactRole> = tx {
        if (queryList("SELECT 1 FROM copies WHERE id=?", arrayOf(copy)) { 1 }.isEmpty())
            throw ApiError(404, "这个副本已不存在。")
        queryList("SELECT id,name FROM creative_characters WHERE copy_id=? ORDER BY rowid", arrayOf(copy)) {
            ContactRole(getString(0), getString(1))
        }
    }

    private fun SQLiteDatabase.identity(key: ContactKey) = queryList(
        "SELECT name,profile FROM creative_characters WHERE copy_id=? AND id=?", key.args(),
    ) { ContactIdentity(getString(0), getString(1)) }.singleOrNull()
        ?: throw ApiError(404, "角色不在这个副本中，或已被删除。")

    private fun SQLiteDatabase.turns(key: ContactKey, recent: Boolean): List<ContactTurn> {
        val order = if (recent) "DESC LIMIT 12" else "ASC"
        val rows = queryList("SELECT request_id,user_text,reply FROM contact_turns WHERE copy_id=? AND character_id=? ORDER BY seq " + order,
            key.args()) { ContactTurn(getString(0), getString(1), getString(2)) }
        return if (recent) rows.asReversed() else rows
    }

    private fun SQLiteDatabase.receipt(key: ContactKey, request: String) = queryList(
        "SELECT user_text,reply FROM contact_turns WHERE copy_id=? AND character_id=? AND request_id=?",
        arrayOf(key.copy, key.role, request),
    ) { ContactTurn(request, getString(0), getString(1)) }.singleOrNull()

    override fun chat(key: ContactKey) = tx {
        identity(key)
        ContactChat(turns(key, false), queryList("SELECT body FROM contact_drafts WHERE copy_id=? AND character_id=?",
            key.args()) { getString(0) }.singleOrNull().orEmpty())
    }

    override fun draft(key: ContactKey, text: String) {
        tx {
            identity(key)
            if (text.isEmpty()) delete("contact_drafts", "copy_id=? AND character_id=?", key.args())
            else insertWithOnConflict("contact_drafts", null,
                values("copy_id" to key.copy, "character_id" to key.role, "body" to text), SQLiteDatabase.CONFLICT_REPLACE)
                .also { check(it != -1L) }
        }
    }

    override fun prepare(key: ContactKey, request: String) = tx {
        val role = identity(key)
        requireActiveContactRequest(key, request)
        val existing = receipt(key, request)
        if (existing != null) ContactContext(role, emptyList(), "", existing)
        else ContactContext(role, turns(key, true), overview(this, key.copy), null, recentCanon(key), playerRoleFor(key.copy))
    }

    override fun accept(key: ContactKey, before: ContactContext, turn: ContactTurn) {
        tx {
            val current = identity(key)
            requireActiveContactRequest(key, turn.id)
            val existing = receipt(key, turn.id)
            if (existing != null) {
                if (existing.userText != turn.userText) throw ApiError(409, "消息已变更。")
                return@tx
            }
            if (current != before.identity || playerRoleFor(key.copy) != before.playerRole ||
                turns(key, true) != before.recent)
                throw ApiError(409, "角色或这段对话已更新，请重新发送。")
            val seq = insertOrThrow("contact_turns", null, values("copy_id" to key.copy, "character_id" to key.role,
                "request_id" to turn.id, "role_name" to current.name, "user_text" to turn.userText, "reply" to turn.reply))
            for (part in 0..1) insertOrThrow("novel_material_order", null, values("copy_id" to key.copy,
                "source" to 2, "origin_id" to seq.toString(), "part" to part, "legacy" to 0))
            delete("contact_drafts", "copy_id=? AND character_id=? AND body=?", arrayOf(key.copy, key.role, turn.userText))
        }
    }

    override fun delete(key: ContactKey, requestIds: Set<String>): ContactChat = tx {
        identity(key)
        require(requestIds.isNotEmpty() && requestIds.none(String::isBlank))
        // Any stale or foreign ID rolls back the entire selection.
        for (batch in requestIds.chunked(350)) {
            val filter = "copy_id=? AND character_id=? AND request_id IN (" + batch.joinToString(",") { "?" } + ")"
            val args = key.args() + batch
            val found = queryList("SELECT COUNT(*) FROM contact_turns WHERE $filter", args) { getInt(0) }.single()
            if (found != batch.size) throw ApiError(409, "部分记录已变化，请重新打开历史记录。")
            execSQL("INSERT INTO contact_deleted_requests(copy_id,character_id,request_id) SELECT copy_id,character_id,request_id FROM contact_turns WHERE $filter", args)
            check(delete("contact_turns", filter, args) == batch.size)
        }
        // Existing cleanup trigger removes both source=2 ledger parts; published
        // mainline/scene text, adopted chapters and other chats are not rewritten.
        execSQL("INSERT OR IGNORE INTO contact_history_revision(copy_id,revision) VALUES(?,0)", arrayOf(key.copy))
        execSQL("UPDATE contact_history_revision SET revision=revision+1 WHERE copy_id=?", arrayOf(key.copy))
        ContactChat(turns(key, false), queryList("SELECT body FROM contact_drafts WHERE copy_id=? AND character_id=?",
            key.args()) { getString(0) }.singleOrNull().orEmpty())
    }

    private fun <T> tx(action: SQLiteDatabase.() -> T): T {
        val db = database()
        db.beginTransactionNonExclusive()
        return try { db.action().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }

    private fun ContactKey.args() = arrayOf(copy, role)
}

/** Only committed, non-rewound material belongs in the copy-wide context. Never query by role name.
 * Other sources appear as attributed background; they are not previous messages sent by this contact.
 */
private fun SQLiteDatabase.recentCanon(key: ContactKey): List<String> {
    val rows = queryList("""SELECT n.seq,m.role,substr(m.body,1,600)
        FROM novel_material_order n JOIN messages m ON m.id=CAST(n.origin_id AS INTEGER)
        JOIN threads t ON t.id=m.thread_id AND t.copy_id=n.copy_id
        WHERE n.copy_id=? AND n.source=0 AND m.complete=1 ORDER BY n.seq DESC LIMIT 6""", arrayOf(key.copy)) {
        getLong(0) to ("主线/" + (if (getString(1) == "user") "用户" else "正文") + "：" + getString(2))
    } + queryList("""SELECT n.seq,n.part,e.place,e.turn,n.origin_id,e.witnesses
        FROM novel_material_order n JOIN scene_events e ON e.copy_id=n.copy_id AND e.tick=n.event_tick
        WHERE n.copy_id=? AND n.source=1 AND e.rewound=0 AND e.turn IS NOT NULL
        AND instr(e.witnesses,?)>0 ORDER BY n.seq DESC LIMIT 6""", arrayOf(key.copy,JSONObject.quote(key.role))) {
        val witnesses = JSONArray(getString(5))
        val seen = (0 until witnesses.length()).any { witnesses.optString(it) == key.role }
        val obj = JSONObject(getString(3))
        val part = getInt(1)
        val reply = if (part == 0) null else com.example.write.world.sceneReplyAtPart(obj, part)
        val line = if (!seen || obj.optString("id") != getString(4) || part > 0 && reply == null) ""
            else "场景/" + getString(2) + "/" + (reply?.optString("name") ?: "用户") + "：" +
                    (reply?.optString("text") ?: obj.optString("words"))
        getLong(0) to line
    }
    var room = 500
    val chosen = mutableListOf<String>()
    for ((_, line) in rows.sortedByDescending { it.first }) {
        if (room < 25) break
        if (line.isBlank()) continue
        val excerpt = fitCreativeText(line, minOf(98, room - 2))
        chosen += excerpt
        room -= estimateCreativeTokens(excerpt) + 2
    }
    return chosen.asReversed()
}
