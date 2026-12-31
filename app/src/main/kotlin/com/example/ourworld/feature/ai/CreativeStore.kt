package com.example.ourworld.feature.ai

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.feature.ai.state.StateCommit
import com.example.ourworld.feature.ai.state.StatePlanChange
import com.example.ourworld.feature.ai.state.prepareCurrentStateCommit
import com.example.ourworld.feature.ai.state.onStage
import com.example.ourworld.feature.ai.state.concreteStateValue
import com.example.ourworld.feature.ai.state.sameStateValue
import com.example.ourworld.feature.ai.state.stateValue
import com.example.ourworld.feature.ai.state.QuickNarrativeOutput
import com.example.ourworld.feature.ai.state.StateBaseline
import com.example.ourworld.feature.ai.state.StatePlanIssue
import com.example.ourworld.feature.ai.state.StatePlanGuard
import com.example.ourworld.feature.ai.state.StateSchema
import com.example.ourworld.feature.ai.state.StateStore
import com.example.ourworld.feature.ai.state.StateWrite
import com.example.write.contacts.createContactTables
import com.example.write.contacts.createContactDeletionTables
import com.example.write.contacts.contactDeletionRevision
import com.example.write.novel.createNovelTables
import com.example.write.novel.migrateNovelMaterials
import com.example.write.novel.recordCreativeNovelTurn
import com.example.write.world.createConversationTables
import com.example.write.world.prepareWorldHardDeletion
import com.example.write.world.createWorldTables
import com.example.write.world.migrateWorldConversations
import com.example.write.world.removeUnusedDefaultWorldScenes
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The only durable cross-feature selection. The fallback permits a usable studio before the first explicit pick. */
internal data class ActiveCreativeCopy(val id: String, val explicit: Boolean)
internal fun SQLiteDatabase.activeCreativeCopy(): ActiveCreativeCopy? =
    queryList("SELECT id,selected FROM copies ORDER BY selected DESC,rowid LIMIT 1") {
        ActiveCreativeCopy(getString(0), getInt(1) != 0)
    }.firstOrNull()

internal data class CreativeCopy(val id: String, val name: String, val recall: Boolean)
internal data class CreativeMessage(val id: Long, val role: String, val text: String, val complete: Boolean,
    val splitInput: Boolean = false)
internal data class StoryTranscriptBatch(val through: Long, val text: String)
internal data class CreativeCheckpoint(val text: String = "", val through: Long = 0, val attempted: Long = 0)
internal data class CreativeMatch(val source: AiThread, val message: CreativeMessage)
internal data class CreativeReplyStart(val threadId: String, val inputId: Long)
internal data class CreativeReplySave(
    val replyId: Long, val updated: Int, val problem: String? = null,
)
private data class CreativeRollbackInput(val body: String, val split: Boolean?)

// 创作记录与原助手分库，副本是所有会话读写和检索的边界。
internal class CreativeStore private constructor(context: Context) : SQLiteOpenHelper(
    context, File(context.noBackupFilesDir, "ai-creative.db").absolutePath, null, 37,
) {
    private val app = context.applicationContext
    val plotThresholdNotices=PlotThresholdNotices()
    val overviewChanges=MutableStateFlow(0L)
    val plotSync by lazy { SharedPlotSync({ writableDatabase }, notices=plotThresholdNotices) { batch ->
        generatePlotPair(com.example.ourworld.core.data.LocalModelClient(app),batch)
    } }
    suspend fun plotCopy() = read { it.activeCreativeCopy()?.id }
    suspend fun plotState(copy:String) = read { it.plotVersion(copy) }
    suspend fun plotCoverage(copy:String) = read { db -> db.transaction { plotCoverage(copy) } }
    suspend fun plotScenes(copy:String) = read { it.plotScenes(copy) }
    suspend fun plotSnapshot(copy:String) = read { db ->
        db.transaction { val v=plotVersion(copy); v to mainlineContext(this,copy,v) }
    }
    suspend fun plotText(copy:String) = read { mainlineContext(it,copy) }

    val storyMemoryLock = Mutex()
    private val editorWrites = Mutex()
    val storyGenerating = MutableStateFlow<StoryMemoryProgress?>(null)

    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

    override fun onOpen(db:SQLiteDatabase) {
        super.onOpen(db)
        // Any staged batch surviving a process shutdown never got its completed
        // reply; drop only that batch and its staged field rows.
        if(!db.isReadOnly && db.version>=33) db.delete("creative_generated_state_attempts",null,null)
        if (!db.isReadOnly && db.version >= 35) db.delete("scene_state_attempts", null, null)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE copies(
                id TEXT PRIMARY KEY, name TEXT NOT NULL, prompt TEXT NOT NULL DEFAULT '', writing_style TEXT NOT NULL DEFAULT '',
                player_role TEXT NOT NULL DEFAULT '',
                recall INTEGER NOT NULL DEFAULT 0, selected INTEGER NOT NULL DEFAULT 0,
                editor_thread TEXT, draft TEXT NOT NULL DEFAULT '',
                next_thread_number INTEGER NOT NULL DEFAULT 0,
                split_input INTEGER NOT NULL DEFAULT 0, scene_draft TEXT NOT NULL DEFAULT '',
                dialogue_draft TEXT NOT NULL DEFAULT '',
                character_memory_frame TEXT, state_enabled INTEGER NOT NULL DEFAULT 0
            )""",
        )
        db.execSQL(
            """CREATE TABLE threads(
                id TEXT PRIMARY KEY, copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE,
                title TEXT NOT NULL, updated INTEGER NOT NULL, summary TEXT NOT NULL DEFAULT '',
                through INTEGER NOT NULL DEFAULT 0, attempted INTEGER NOT NULL DEFAULT 0
            )""",
        )
        db.execSQL(
            """CREATE TABLE messages(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                thread_id TEXT NOT NULL REFERENCES threads(id) ON DELETE CASCADE,
                role TEXT NOT NULL, body TEXT NOT NULL, complete INTEGER NOT NULL, input_split INTEGER
            )""",
        )
        db.execSQL("CREATE INDEX creative_threads_copy ON threads(copy_id, updated)")
        db.execSQL("CREATE INDEX creative_messages_thread ON messages(thread_id, id)")
        createReplyReferences(db)
        createCharacters(db)
        createCharacterInteractions(db)
        createRetiredCharacterMemory(db)
        StateStore.create(db)
        StateStore.createUndo(db)
        createStoryMemory(db)
        createOneLineDrafts(db)
        createScopedContinuation(db)
        createWorldTables(db)
        createConversationTables(db)
        createNovelTables(db)
        prepareWorldHardDeletion(db)
        createContactTables(db)
        createContactDeletionTables(db)
        createSharedPlot(db)
        createMemoryCycles(db)
        createMemoryBoundary(db)
        HistoryState.create(db)
        GeneratedState.create(db)
        addSceneRoleFields(db)
        createSceneAttempts(db)
        insertCopy(db, "创作副本")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1 until newVersion && newVersion in 22..37) { "创作数据库缺少对应迁移" }
        if (oldVersion < 2) migrateDirectory(db)
        if (oldVersion < 3) {
            // 保留原普通草稿，已有副本升级时以普通输入打开。
            db.execSQL("ALTER TABLE copies ADD COLUMN split_input INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE copies ADD COLUMN scene_draft TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE copies ADD COLUMN dialogue_draft TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 4) createReplyReferences(db)
        if (oldVersion < 5) createCharacters(db)
        if (oldVersion < 6) {
            db.execSQL("ALTER TABLE copies ADD COLUMN character_memory_frame TEXT")
            if (oldVersion >= 5) {
                db.execSQL("ALTER TABLE creative_characters ADD COLUMN current_memory TEXT NOT NULL DEFAULT '{}'")
            }
        }
        if (oldVersion < 7) createCharacterInteractions(db)
        if (oldVersion < 8) retireDefaultCharacterMemory(db)
        if (oldVersion < 9) createRetiredMemoryRules(db)
        else if (oldVersion < 10) migrateKeywordRules(db)
        if (oldVersion < 11) StateStore.create(db)
        if (oldVersion < 12) {
            db.execSQL("ALTER TABLE copies ADD COLUMN state_enabled INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE messages ADD COLUMN input_split INTEGER")
            StateStore.createUndo(db)
        }
        if (oldVersion < 13) {
            createStoryMemory(db)
            for (copy in db.queryList("SELECT id FROM copies") { getString(0) }) {
                val ordered = db.queryList("SELECT t.id ${LEGACY_DIRECTORY_FROM}", arrayOf(copy)) { getString(0) }
                ordered.forEachIndexed { index, id ->
                    db.update("threads", values("story_order" to index + 1), "id=?", arrayOf(id))
                }
                // 旧版全副本动态状态只能确认是最新快照，归在迁移时的末章。
                CreativeStoryState.seed(db, copy, ordered.lastOrNull(), readState(db, copy))
            }
        }
        if (oldVersion < 14) recoverStoryCompletion(db)
        // 旧版默认开启，无法区分主动开启和初始值。升级仅关闭开关，保留字段、规则及全部状态。
        if (oldVersion < 15) db.execSQL("UPDATE copies SET state_enabled=0")
        if (oldVersion < 16) createOneLineDrafts(db)
        if (oldVersion < 17) createWorldTables(db)
        if (oldVersion < 18) migrateWorldConversations(db)
        if (oldVersion < 19) migrateNovelMaterials(db)
        if (oldVersion < 20) createScopedContinuation(db)
        if (oldVersion < 21) prepareWorldHardDeletion(db)
        if (oldVersion < 22) createContactTables(db)
        if (newVersion >= 23 && oldVersion < 23) createSharedPlot(db)
        if(newVersion>=24 && oldVersion==23 && db.queryList("PRAGMA table_info(plot_attempt)"){getString(1)}.none{it=="issue"})
            db.execSQL("ALTER TABLE plot_attempt ADD COLUMN issue TEXT NOT NULL DEFAULT ''")
        if (newVersion >= 25 && oldVersion < 25) createMemoryCycles(db)
        if (newVersion >= 26 && oldVersion < 26) createMemoryBoundary(db)
        // 旧版共用文本原样留在世界栏，避免按关键词拆分误删用户设定。
        if (newVersion >= 27 && oldVersion < 27) db.execSQL("ALTER TABLE copies ADD COLUMN writing_style TEXT NOT NULL DEFAULT ''")
        if (newVersion >= 28 && oldVersion < 28) db.execSQL("ALTER TABLE copies ADD COLUMN player_role TEXT NOT NULL DEFAULT ''")
        if (newVersion >= 29 && oldVersion < 29) createContactDeletionTables(db)
        if (newVersion >= 30 && oldVersion < 30) removeUnusedDefaultWorldScenes(db)
        if (newVersion >= 31 && oldVersion < 31) createOverviewReset(db)
        if (newVersion >= 32 && oldVersion < 32) HistoryState.create(db)
        if (newVersion >= 33 && oldVersion < 33) GeneratedState.create(db)
        if (newVersion >= 34 && oldVersion < 34) addSceneRoleFields(db)
        if (newVersion >= 35 && oldVersion < 35) createSceneAttempts(db)
        if (newVersion >= 36 && oldVersion in 23..35) createSessionReferences(db)
        if (newVersion >= 37 && oldVersion in 23..36) installScenePlotEditTrigger(db)
    }

    private fun createSceneAttempts(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE scene_state_attempts(
            id TEXT PRIMARY KEY, copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE,
            conversation_id TEXT NOT NULL, states TEXT NOT NULL, UNIQUE(copy_id, conversation_id)
        )""")
    }

    private fun addSceneRoleFields(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE scene_conversations ADD COLUMN role_fields TEXT")
    }

    // 使用自增消息编号而非时间。撤回、重启或切换会话都不会让旧记录重新进入新周期。
    private fun createMemoryBoundary(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE copies ADD COLUMN memory_after INTEGER")
        // 旧版没有记录重开时刻，已重开的副本保留现有状态，从升级时隔离旧原文。
        db.execSQL("""UPDATE copies SET memory_after=(SELECT COALESCE(MAX(id),0) FROM messages)
            WHERE state_enabled=1 AND memory_cycle>1""")
    }

    // 升级不清空旧档案。多人场景按会话独立开关，创作副本沿用已有开关。
    private fun createMemoryCycles(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE copies ADD COLUMN memory_cycle INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE scene_conversations ADD COLUMN memory_cycle INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE creative_story_state ADD COLUMN pending INTEGER NOT NULL DEFAULT 0")
    }

    private fun createOneLineDrafts(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE one_line_drafts(
            copy_id TEXT PRIMARY KEY REFERENCES copies(id) ON DELETE CASCADE,
            payload TEXT NOT NULL
        )""")
    }

    private fun createScopedContinuation(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE copies ADD COLUMN auto_overview INTEGER NOT NULL DEFAULT 1")
        db.execSQL("""CREATE TABLE continuation_drafts(
            copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE,
            scope TEXT NOT NULL,
            payload TEXT NOT NULL,
            PRIMARY KEY(copy_id,scope)
        )""")
    }

    suspend fun autoOverview(copy: String): Boolean = read { db ->
        db.queryList("SELECT auto_overview FROM copies WHERE id=?", arrayOf(copy)) { getInt(0) != 0 }.single()
    }

    suspend fun setAutoOverview(copy: String, enabled: Boolean) = write { db ->
        db.transaction {
            val old = queryList("SELECT auto_overview FROM copies WHERE id=?", arrayOf(copy)) { getInt(0) != 0 }.single()
            if (old != enabled) check(update("copies", values("auto_overview" to if (enabled) 1 else 0), "id=?", arrayOf(copy)) == 1)
            old != enabled
        }
    }

    // The chapter-only view must not suggest a shared retry for another copy or for cleared turns.
    suspend fun pendingChapterPlot(copy: String, thread: String): PlotCoverage? = read { db ->
        db.transaction {
            if (activeCreativeCopy()?.id != copy) return@transaction null
            val version = plotVersion(copy)
            val hasChapter = !version.current && queryList(
                "SELECT 1 FROM plot_turn WHERE copy_id=? AND kind=0 AND scope=? AND seq>? LIMIT 1",
                arrayOf(copy, thread, version.through.toString()),
            ) { true }.isNotEmpty()
            if (hasChapter) plotCoverage(copy) else null
        }
    }

    suspend fun overviewReset()=read { it.overviewReset() }
    suspend fun clearAllOverviews() {
        write { db -> db.transaction {
            // Global cutoffs: never reconstruct data already present when the author cleared.
            execSQL("""UPDATE overview_reset SET version=version+1,
                message_floor=MAX(message_floor,COALESCE((SELECT MAX(id) FROM messages),0)),
                plot_floor=MAX(plot_floor,COALESCE((SELECT MAX(seq) FROM plot_turn),0)) WHERE singleton=1""")
            execSQL("INSERT OR IGNORE INTO plot_revision(copy_id,revision,unsafe_legacy) SELECT id,0,1 FROM copies")
            execSQL("UPDATE plot_revision SET revision=revision+1,unsafe_legacy=1")
            delete("plot_step",null,null)
            delete("plot_attempt",null,null)
            delete("creative_story_memory",null,null)
            delete("creative_story_used",null,null)
            update("threads",values("summary" to "","through" to 0,"attempted" to 0),null,null)
            update("plot_reference",values("source_label" to "","full_text" to "","early_text" to ""),null,null)
            delete("plot_session_reference",null,null)
            // A reference combines generated summary + raw quoted excerpts. Remove only the former.
            for((id,source,pos,snippet) in queryList("SELECT thread_id,source_id,position,snippet FROM reply_references WHERE snippet LIKE '早期摘要：%'"){
                RefSummary(getString(0),getString(1),getInt(2),getString(3))
            }) {
                val mark=snippet.indexOf("\n上一章结尾：")
                if(mark>=0) update("reply_references",values("snippet" to snippet.substring(mark+1)),
                    "thread_id=? AND source_id=? AND position=?",arrayOf(id,source,pos.toString()))
                else delete("reply_references","thread_id=? AND source_id=? AND position=?",arrayOf(id,source,pos.toString()))
            }
            // Historical scene summary snapshots are metadata. Preserve all other JSON fields.
            val sceneRows=queryList("SELECT copy_id,tick FROM scene_events WHERE turn LIKE '%\"plotReference\"%'"){
                getString(0) to getLong(1)
            }
            for((copy,tick) in sceneRows) {
                val args=arrayOf(copy,tick.toString())
                val turn=queryList("SELECT turn FROM scene_events WHERE copy_id=? AND tick=?",args){getString(0)}.single()
                val obj=org.json.JSONObject(turn)
                if(obj.has("plotReference")) {
                    obj.put("plotReference","")
                    obj.remove("sessionReference")
                    update("scene_events",values("turn" to obj.toString()),"copy_id=? AND tick=?",args)
                }
            }
        } }
        plotThresholdNotices.pending.value=emptyList()
        overviewChanges.value=overviewChanges.value+1
    }
    private data class RefSummary(val id:String,val source:String,val pos:Int,val snippet:String)

    suspend fun contactRevision(copy: String) = read { db -> db.contactDeletionRevision(copy) }

    suspend fun oneLineDraft(copy: String, scope: String): StoryDraft? = read { db ->
        db.queryList("SELECT payload FROM continuation_drafts WHERE copy_id=? AND scope=?", arrayOf(copy, scope)) {
            decodeStory(getString(0))
        }.singleOrNull() ?: db.queryList("SELECT payload FROM one_line_drafts WHERE copy_id=?", arrayOf(copy)) {
            decodeStory(getString(0))
        }.singleOrNull()
    }

    suspend fun saveOneLineDraft(copy: String, scope: String, story: StoryDraft) = write { db ->
        val source = checkNotNull(story.source).also { check(it.copyId == copy) }
        db.transaction {
            if (source.usesContactEvidence && source.contactRevision != contactDeletionRevision(copy))
                throw StoryIssue("私聊历史已撤回，这份续写预览已失效，请重新续写。")
            if (source.memoryKey != null && activeCycle(this, copy) != JSONArray(source.memoryKey).getLong(0))
                throw StoryIssue("角色记忆已切换，已停止续写。")
            val encoded=encodeStory(story)
            com.example.ourworld.core.data.requireChatStorage(encoded)
            execSQL("INSERT OR REPLACE INTO continuation_drafts(copy_id,scope,payload) VALUES(?,?,?)",
                arrayOf(copy, scope, encoded))
        }
    }

    // Keep the next segment isolated from the adopted archive. A partial preview
    // can only adopt statePacket, never the next segment that has no prose yet.
    suspend fun stageStorySegment(copy: String, scope: String, story: StoryDraft, guard: StatePlanGuard,
        work: GeneratedStateWork, packet: String): String = write { db ->
        db.transaction {
            val thread = requireNotNull(story.source).thread
            requirePlanCurrent(copy, thread, guard)
            if (hasGeneratedAttempt(copy) || generatedWork(copy, thread, guard) != work)
                throw StoryIssue("角色设定或剧情已变化，续写预览已保留。")
            val args = arrayOf(copy, scope)
            fun payload() = queryList("SELECT payload FROM continuation_drafts WHERE copy_id=? AND scope=?", args) {
                getString(0)
            }.singleOrNull() ?: throw StoryIssue("续写预览已不存在。")
            if (decodeStory(payload()) != story) throw StoryIssue("续写预览已更新，请重新打开。")
            val encoded = JSONObject(encodeStory(story)).put("nextState", packet).toString()
            com.example.ourworld.core.data.requireChatStorage(encoded)
            check(update("continuation_drafts", values("payload" to encoded), "copy_id=? AND scope=?", args) == 1)
            JSONObject(payload()).getString("nextState").also {
                if (it != packet) throw StoryIssue("本段角色状态未完整写入，已暂停续写。")
            }
        }
    }

    suspend fun clearOneLineDraft(copy: String, scope: String, legacy: Boolean) = write { db ->
        if (legacy) db.delete("one_line_drafts", "copy_id=?", arrayOf(copy))
        else db.delete("continuation_drafts", "copy_id=? AND scope=?", arrayOf(copy, scope))
        Unit
    }

    private fun SQLiteDatabase.tail(copy: String, thread: String?): Long = if (thread == null) 0L else
        queryList("SELECT COALESCE(MAX(m.id),0) FROM threads t LEFT JOIN messages m ON m.thread_id=t.id WHERE t.copy_id=? AND t.id=? GROUP BY t.id",
            arrayOf(copy, thread)) { getLong(0) }.singleOrNull()
            ?: throw StoryIssue("当前会话已不存在。")

    suspend fun storyTail(copy: String, thread: String?): Long = read { it.tail(copy, thread) }

    /** Adopt a continuation as an ordinary complete turn without running inference or clearing unsent text. */
    suspend fun acceptStory(copy: String, scope: String, story: StoryDraft,
        generated: GeneratedStateAttempt? = null): String = write { db ->
        val source = checkNotNull(story.source)
        check(source.copyId == copy && source.chapter == null && story.body.isNotBlank())
        db.transaction {
            val payload = queryList("SELECT payload FROM continuation_drafts WHERE copy_id=? AND scope=?", arrayOf(copy, scope)) {
                getString(0)
            }.singleOrNull()
            if (source.usesContactEvidence && source.contactRevision != contactDeletionRevision(copy))
                throw StoryIssue("私聊历史已撤回，这份续写预览已失效，请重新续写。")
            if(source.overviewVersion!=overviewReset().version) throw StoryIssue("剧情概要已清空；续写预览仍保留。")
            if (payload == null || decodeStory(payload) != story || tail(copy, source.thread) != source.tailId)
                throw StoryIssue("会话已经变化，未写入；续写预览仍保留。")
            if (generated == null) {
                if (activeCycle(this, copy) != null || source.memoryKey != null)
                    throw StoryIssue("角色记忆已变化，续写预览已保留。")
            } else {
                requirePlanCurrent(copy, source.thread, generated.guard)
                if (!generatedAttemptCurrent(copy, generated, source.thread) ||
                    generatedWork(copy, source.thread, generated.guard).basis != generated.basis)
                    throw StoryIssue("角色记忆或剧情已变化，续写预览已保留。")
            }
            val id = source.thread ?: UUID.randomUUID().toString().also { newId ->
                val number = queryList("SELECT next_thread_number FROM copies WHERE id=?", arrayOf(copy)) { getLong(0) }.single()
                insertOrThrow("threads", null, values("id" to newId, "copy_id" to copy, "title" to number.toString(),
                    "updated" to System.currentTimeMillis(), "story_order" to (number + 1)))
                update("copies", values("next_thread_number" to number + 1), "id=?", arrayOf(copy))
            }
            if (source.thread == null) attachPending(copy, id, generated?.id)
            val input = appendMessage(this, copy, id, "user",
                story.seed.takeIf(String::isNotBlank)?.let { "一句话续写：$it" } ?: "一句话续写", true, inputSplit = false)
            val reply = appendMessage(this, copy, id, "assistant", story.body, true)
            saveUsedPlot(input, source.reference)
            if (generated != null) confirmGeneratedState(copy, reply, generated)
            insertOrThrow("creative_state_turns", null, values("input_id" to input, "reply_id" to reply,
                "changed" to (generated?.changed ?: 0)))
            recordCreativeNovelTurn(copy, input, reply)
            update("copies", values("editor_thread" to id), "id=?", arrayOf(copy))
            delete("continuation_drafts", "copy_id=? AND scope=?", arrayOf(copy, scope))
            id
        }
    }

    private fun recoverStoryCompletion(db: SQLiteDatabase) {
        // 旧版把状态提交失败也标成正文未完成。仅恢复正文正常结束的记录，并让覆盖过缺口的概要重新生成。
        val recoverable = """SELECT m.id,m.thread_id FROM messages m JOIN creative_state_turns s ON s.reply_id=m.id
            WHERE m.role='assistant' AND m.complete=0 AND s.problem<>?"""
        val args = arrayOf(INTERRUPTED_STORY_REPLY)
        val affected = db.queryList(
            """SELECT t.copy_id,MIN(t.story_order) FROM ($recoverable) r JOIN threads t ON t.id=r.thread_id
               GROUP BY t.copy_id""", args,
        ) { getString(0) to getLong(1) }
        for ((copy, start) in affected) {
            db.update("creative_story_memory", values("total_key" to "", "total" to "", "failure" to ""),
                "thread_id IN (SELECT id FROM threads WHERE copy_id=? AND story_order>=?)", arrayOf(copy, start.toString()))
        }
        db.execSQL("""UPDATE creative_story_memory SET overview='', through=0, failure=''
            WHERE EXISTS(SELECT 1 FROM ($recoverable) r WHERE r.thread_id=creative_story_memory.thread_id
                         AND r.id<=creative_story_memory.through)""", args)
        db.execSQL("UPDATE messages SET complete=1 WHERE id IN (SELECT id FROM ($recoverable))", args)
    }

    private fun createStoryMemory(db: SQLiteDatabase) {
        // 独立保存剧情概要，旧的长对话压缩缓存可继续沿用。
        db.execSQL("ALTER TABLE threads ADD COLUMN story_order INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX creative_story_order ON threads(copy_id,story_order)")
        db.execSQL("""CREATE TABLE creative_story_memory(
            thread_id TEXT PRIMARY KEY REFERENCES threads(id) ON DELETE CASCADE,
            through INTEGER NOT NULL DEFAULT 0, overview TEXT NOT NULL DEFAULT '',
            total_key TEXT NOT NULL DEFAULT '', total TEXT NOT NULL DEFAULT '', failure TEXT NOT NULL DEFAULT '')""")
        db.execSQL("""CREATE TABLE creative_story_used(
            thread_id TEXT PRIMARY KEY REFERENCES threads(id) ON DELETE CASCADE,
            source_id TEXT NOT NULL, title TEXT NOT NULL, version TEXT NOT NULL, body TEXT NOT NULL)""")
        CreativeStoryState.create(db)
    }

    private fun migrateKeywordRules(db: SQLiteDatabase) {
        // 旧规则延续整句匹配，关键词规则使用单独的索引。
        db.execSQL("ALTER TABLE creative_memory_rules RENAME TO creative_memory_rules_v9")
        createRetiredMemoryRules(db)
        db.execSQL(
            """INSERT INTO creative_memory_rules(id,copy_id,character_id,trigger_text,operation,topic,result,enabled)
               SELECT id,copy_id,character_id,trigger_text,operation,topic,result,enabled FROM creative_memory_rules_v9 ORDER BY rowid""",
        )
        db.execSQL("DROP TABLE creative_memory_rules_v9")
    }

    private fun createRetiredMemoryRules(db: SQLiteDatabase) {
        // 仅供历史 v8/v9 迁移兼容；已停用的规则不再读取或修改，新数据库不创建此表。
        db.execSQL(
            """CREATE TABLE creative_memory_rules(
                id TEXT PRIMARY KEY,
                copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE,
                character_id TEXT NOT NULL REFERENCES creative_characters(id) ON DELETE CASCADE,
                trigger_text TEXT NOT NULL, operation TEXT NOT NULL, topic TEXT NOT NULL, result TEXT NOT NULL,
                enabled INTEGER NOT NULL CHECK(enabled IN (0,1)),
                match_type TEXT NOT NULL DEFAULT 'Exact' CHECK(match_type IN ('Exact','Keywords')),
                clothing_words TEXT NOT NULL DEFAULT ''
            )""",
        )
        db.execSQL("CREATE INDEX creative_rule_character_v10 ON creative_memory_rules(character_id)")
        db.execSQL(
            "CREATE UNIQUE INDEX creative_rule_exact ON creative_memory_rules(copy_id,trigger_text) WHERE match_type='Exact'",
        )
        db.execSQL(
            """CREATE UNIQUE INDEX creative_rule_keywords
               ON creative_memory_rules(copy_id,character_id,trigger_text,clothing_words) WHERE match_type='Keywords'""",
        )
    }

    private fun createRetiredCharacterMemory(db: SQLiteDatabase) {
        // 升级前的原值仅供恢复，角色上下文与编辑器都不读取这张表。
        db.execSQL(
            """CREATE TABLE retired_character_memory(
                character_id TEXT PRIMARY KEY REFERENCES creative_characters(id) ON DELETE CASCADE,
                memory TEXT NOT NULL
            )""",
        )
    }

    private fun retireDefaultCharacterMemory(db: SQLiteDatabase) {
        createRetiredCharacterMemory(db)
        val copies = db.queryList("SELECT id,character_memory_frame FROM copies") { getString(0) to getString(1) }
        copies.forEach { (copy, savedFrame) ->
            val frame = decodeMemoryFrame(savedFrame, legacyCharacterMemoryFrame)
            val retired = frame.filter { it in legacyCharacterMemoryFrame }
            if (retired.isEmpty()) return@forEach

            val kept = frame - retired.toSet()
            val keptIds = kept.mapTo(mutableSetOf()) { it.id }
            val retiredIds = retired.mapTo(mutableSetOf()) { it.id }
            db.update("copies", values("character_memory_frame" to encodeMemoryFrame(kept)), "id=?", arrayOf(copy))
            val memories = db.queryList(
                "SELECT id,current_memory FROM creative_characters WHERE copy_id=?", arrayOf(copy),
            ) { getString(0) to CreativeCharacterMemory.decode(getString(1)) }
            for ((id, memory) in memories) {
                val archived = memory.keeping(retiredIds).copy(states = emptyList(), nextStateId = 1, fieldsAfterSummary = emptySet())
                if (archived.fields.isEmpty()) continue
                db.insertOrThrow("retired_character_memory", null, values("character_id" to id, "memory" to archived.encode()))
                // 有概述时，只继承明确比概述更新的值，避免让过时的预置要素重新生效。
                val current = retired.filter { memory.summary.isBlank() || it.id in memory.fieldsAfterSummary }
                    .mapNotNull { field -> memory[field.id].takeIf(String::isNotBlank)?.let { field.title to it } }
                    .toMap()
                writeCharacterMemory(db, copy, id, memory.keeping(keptIds).withCurrentStates(current))
            }
        }
    }

    private fun createCharacterInteractions(db: SQLiteDatabase) {
        // 每轮只关联原始消息。删除角色或章节时，让外键清理对应互动。
        db.execSQL(
            """CREATE TABLE character_interactions(
                character_id TEXT NOT NULL REFERENCES creative_characters(id) ON DELETE CASCADE,
                input_id INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
                reply_id INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
                PRIMARY KEY(character_id,reply_id)
            )""",
        )
        db.execSQL("CREATE INDEX creative_interaction_input ON character_interactions(input_id)")
        db.execSQL("CREATE INDEX creative_interaction_reply ON character_interactions(reply_id)")
    }

    private fun createCharacters(db: SQLiteDatabase) {
        // 角色卡归属副本，现有提示词独立保留，删除副本时清理其角色。
        db.execSQL(
            """CREATE TABLE creative_characters(
                id TEXT PRIMARY KEY, copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE,
                name TEXT COLLATE NOCASE NOT NULL, profile TEXT NOT NULL,
                current_memory TEXT NOT NULL DEFAULT '{}',
                UNIQUE(copy_id,name)
            )""",
        )
    }

    private fun createReplyReferences(db: SQLiteDatabase) {
        // 每章只保留最近一次回复引用的片段。删除来源或使用者章节时同步清理。
        db.execSQL(
            """CREATE TABLE reply_references(
                thread_id TEXT NOT NULL REFERENCES threads(id) ON DELETE CASCADE,
                source_id TEXT NOT NULL REFERENCES threads(id) ON DELETE CASCADE,
                position INTEGER NOT NULL, snippet TEXT NOT NULL,
                PRIMARY KEY(thread_id,position)
            )""",
        )
        db.execSQL("CREATE INDEX creative_reply_reference_source ON reply_references(source_id)")
    }

    private fun migrateDirectory(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE copies ADD COLUMN next_thread_number INTEGER NOT NULL DEFAULT 0")
        val copies = db.queryList("SELECT id FROM copies") { getString(0) }
        copies.forEach { copy ->
            // 旧版用首句生成标题。只给这种自动标题编号，并保留会话及其关联记录。
            val directory = db.queryList("SELECT t.id,t.title,first.body $LEGACY_DIRECTORY_FROM", arrayOf(copy)) {
                Triple(getString(0), getString(1), getString(2))
            }
            directory.forEachIndexed { number, (id, title, firstMessage) ->
                if (title == firstMessage?.lineSequence()?.first()?.take(40)) {
                    db.update("threads", values("title" to number.toString()), "copy_id=? AND id=?", arrayOf(copy, id))
                }
            }
            db.update("copies", values("next_thread_number" to directory.size), "id=?", arrayOf(copy))
        }
    }

    suspend fun copiesWithSelection() = read { db ->
        db.queryList("SELECT id,name,recall,selected FROM copies ORDER BY rowid") {
            CreativeCopy(getString(0), getString(1), getInt(2) != 0) to (getInt(3) != 0)
        }
    }

    suspend fun copies() = read { db ->
        db.queryList("SELECT id,name,recall FROM copies ORDER BY rowid") {
            CreativeCopy(getString(0), getString(1), getInt(2) != 0)
        }
    }

    suspend fun selected() = read { db ->
        checkNotNull(db.activeCreativeCopy()).id
    }

    suspend fun select(copy: String) = write { db ->
        db.transaction {
            update("copies", values("selected" to 0), "selected=1", null)
            check(update("copies", values("selected" to 1), "id=?", arrayOf(copy)) == 1)
        }
    }

    // Chapter-scoped copies do not change the standalone writing desk's selected copy.
    suspend fun createChapterCopy(name: String, recall: Boolean = false) = write { db -> insertCopy(db, name, recall) }

    suspend fun createAndSelect(name: String, recall: Boolean) = write { db ->
        db.transaction {
            update("copies", values("selected" to 0), "selected=1", null)
            insertCopy(this, name, recall, selected = true)
        }
    }

    suspend fun updateCopy(copy: String, name: String, recall: Boolean) = write { db ->
        db.update("copies", values("name" to name, "recall" to if (recall) 1 else 0), "id=?", arrayOf(copy))
        Unit
    }

    suspend fun removeCopy(copy: String) = write { db ->
        db.transaction {
            val removingActive = activeCreativeCopy()?.id == copy
            delete("copies", "id=?", arrayOf(copy))
            val fallback = activeCreativeCopy()
            if (fallback == null) insertCopy(this, "创作副本", selected = true)
            else if (removingActive && !fallback.explicit)
                update("copies", values("selected" to 1), "id=?", arrayOf(fallback.id))
        }
        Unit
    }

    suspend fun playerRole(copy: String) = read { db -> db.playerRoleFor(copy) }
    suspend fun savePlayerRole(copy: String, card: PlayerRoleCard) = write { db -> db.writePlayerRole(copy, card) }

    suspend fun writingSettings(copy: String) = read { db -> db.settingsForCopy(copy) }

    private fun SQLiteDatabase.settingsForCopy(copy: String) =
        queryList("SELECT prompt,writing_style FROM copies WHERE id=?", arrayOf(copy)) {
            WritingSettings(getString(0), getString(1))
        }.singleOrNull() ?: throw ApiError(404, "副本已删除")

    suspend fun prompt(copy: String) = writingSettings(copy).combined()

    // 独立更新一栏。保留两个页面共享的原请求预算，切换副本不能覆盖另一份设定。
    suspend fun saveWriting(copy: String, style: Boolean, text: String) = write { db ->
        db.transaction {
            val current = settingsForCopy(copy)
            val next = if (style) current.copy(style = text) else current.copy(world = text)
            if (estimateCreativeTokens(next.combined()) > 2400)
                throw ApiError(422, "世界与文风合计过长，请精简后保存")
            val field = if (style) "writing_style" else "prompt"
            check(update("copies", values(field to text), "id=?", arrayOf(copy)) == 1)
        }
    }

    suspend fun savePrompt(copy: String, prompt: String) = saveWriting(copy, false, prompt)

    // 预览不入库。确认后再次核对副本及姓名，整批插入使用同一事务。
    suspend fun importCast(copy: String, roles: List<CastDraft>) = write { db ->
        db.transaction {
            if (activeCreativeCopy()?.id != copy) throw ApiError(409, "选中副本已变化，请返回角色页重新选择")
            val names = queryList("SELECT name FROM creative_characters WHERE copy_id=?", arrayOf(copy)) { getString(0) }
            val checked = checkedCast(roles, names)
            checked.forEach { role ->
                insertOrThrow("creative_characters", null, values("id" to UUID.randomUUID().toString(),
                    "copy_id" to copy, "name" to role.name, "profile" to role.profile))
            }
        }
    }

    suspend fun characters(copy: String) = read { db ->
        db.queryList(
            "$CHARACTER_WITH_INTERACTION WHERE c.copy_id=? ORDER BY c.rowid",
            arrayOf(copy),
            { creativeCharacter(db) },
        )
    }

    suspend fun storyCharacters(copy: String, thread: String?, recall: Boolean) = read { db ->
        // 先限制来源，再挑每个角色最近一次互动，以免后章覆盖可用的前章记录。
        db.queryList(
            """$CHARACTER_INTERACTION_COLUMNS
               LEFT JOIN character_interactions i ON i.character_id=c.id AND i.reply_id=(
                   SELECT ci.reply_id FROM character_interactions ci
                   JOIN messages r ON r.id=ci.reply_id JOIN threads src ON src.id=r.thread_id
                   WHERE ci.character_id=c.id AND src.copy_id=c.copy_id AND (src.id=? OR (?='1' AND
                         src.story_order<COALESCE((SELECT story_order FROM threads WHERE copy_id=c.copy_id AND id=?),
                                                  9223372036854775807)))
                   ORDER BY src.story_order DESC,ci.reply_id DESC LIMIT 1)
               $CHARACTER_INTERACTION_MESSAGES WHERE c.copy_id=? ORDER BY c.rowid""",
            arrayOf(thread.orEmpty(), if (recall) "1" else "0", thread.orEmpty(), copy),
        ) { creativeCharacter(db).copy(memory = CreativeCharacterMemory()) }
    }

    suspend fun saveCharacter(copy: String, id: String?, name: String, profile: String): CreativeCharacter? = write { db ->
        requireCharacterProfileFits(profile, name)
        val data = values("name" to name, "profile" to profile)
        if (id == null) {
            val newId = UUID.randomUUID().toString()
            data.put("id", newId)
            data.put("copy_id", copy)
            db.insertOrThrow("creative_characters", null, data)
            CreativeCharacter(newId, name, profile)
        } else if (db.update("creative_characters", data, "copy_id=? AND id=?", arrayOf(copy, id)) == 1) {
            db.queryList(
                "$CHARACTER_WITH_INTERACTION WHERE c.copy_id=? AND c.id=?",
                arrayOf(copy, id),
                { creativeCharacter(db) },
            ).firstOrNull()
        } else {
            null
        }
    }

    suspend fun memoryFrame(copy: String) = read { db -> readMemoryFrame(db, copy) }

    private fun readMemoryFrame(db: SQLiteDatabase, copy: String): List<CharacterMemoryField> =
        db.queryList(
            "SELECT character_memory_frame FROM copies WHERE id=?", arrayOf(copy),
        ) { decodeMemoryFrame(getString(0)) }.single()

    private fun writeCharacterMemory(db: SQLiteDatabase, copy: String, id: String, memory: CreativeCharacterMemory) =
        db.update("creative_characters", values("current_memory" to memory.encode()), "copy_id=? AND id=?", arrayOf(copy, id))

    suspend fun storyState(copy: String, thread: String?, recall: Boolean) = read { db ->
        db.transaction { readStoryState(this, copy, thread, recall) }
    }

    suspend fun stateEnabled(copy: String) = read { db -> readStateEnabled(db, copy) }

    suspend fun memoryBoundary(copy: String) = read { db ->
        db.queryList("SELECT memory_after FROM copies WHERE id=? AND state_enabled=1 AND memory_after IS NOT NULL",
            arrayOf(copy)) { getLong(0) }.singleOrNull()
    }

    suspend fun memoryCycle(copy: String) = read { db -> activeCycle(db, copy) }

    private fun activeCycle(db: SQLiteDatabase, copy: String) = db.queryList(
        "SELECT memory_cycle FROM copies WHERE id=? AND state_enabled=1", arrayOf(copy),
    ) { getLong(0) }.singleOrNull()

    // 旧版本关闭时会保留档案。不能在数据库升级时直接清掉这些数据。
    suspend fun hasDormantMemory(copy: String) = read { db ->
        db.queryList("""SELECT EXISTS(SELECT 1 FROM creative_story_state WHERE copy_id=?)
            OR EXISTS(SELECT 1 FROM character_interactions i JOIN creative_characters c ON c.id=i.character_id WHERE c.copy_id=?)""",
            arrayOf(copy, copy)) { getInt(0) == 1 }.single()
    }

    suspend fun setStateEnabled(copy: String, enabled: Boolean, resetPrevious: Boolean = false) = write { db ->
        db.transaction {
            if (readStateEnabled(this, copy) == enabled) return@transaction
            val args = arrayOf(copy)
            delete("creative_generated_state_attempts","copy_id=?",args)
            // 只清理动态档案和回放缓存，正文、规则、剧情概要及角色设定不变。
            if (!enabled || resetPrevious) {
                val roles = "character_id IN (SELECT id FROM creative_characters WHERE copy_id=?)"
                val replies = "reply_id IN (SELECT m.id FROM messages m JOIN threads t ON m.thread_id=t.id WHERE t.copy_id=?)"
                delete("creative_history_state_batch", "copy_id=?", args)
                delete("creative_story_state", "copy_id=?", args)
                // Discard preview plans too, without deleting the author's preview text.
                queryList("SELECT scope,payload FROM continuation_drafts WHERE copy_id=?", args) {
                    getString(0) to getString(1)
                }.forEach { (scope, raw) ->
                    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return@forEach
                    if (json.has("statePacket") || json.has("nextState")) {
                        json.remove("statePacket")
                        json.remove("nextState")
                        update("continuation_drafts", values("payload" to json.toString()),
                            "copy_id=? AND scope=?", arrayOf(copy, scope))
                    }
                }
                delete("creative_scene_states", "copy_id=?", args)
                delete("creative_character_states", roles, args)
                delete("character_interactions", roles, args)
                delete("retired_character_memory", roles, args)
                update("creative_characters", values("current_memory" to "{}"), "copy_id=?", args)
                delete("creative_state_undo", replies, args)
                update("creative_state_turns", values("changed" to 0, "undo_schema" to null), replies, args)
            }
            // 重开时限制旧对话原文。已保存的剧情概要由独立开关和概要清空位置控制。
            execSQL("""UPDATE copies SET state_enabled=?, memory_cycle=memory_cycle+1,
                memory_after=CASE WHEN ?=1 AND (memory_cycle>0 OR ?=1)
                    THEN (SELECT COALESCE(MAX(id),0) FROM messages) ELSE NULL END WHERE id=?""",
                arrayOf<Any>(if (enabled) 1 else 0, if (enabled) 1 else 0, if (resetPrevious) 1 else 0, copy))
            check(readStateEnabled(this, copy) == enabled)
        }
    }

    private fun readStateEnabled(db: SQLiteDatabase, copy: String) = db.queryList(
        "SELECT state_enabled FROM copies WHERE id=?", arrayOf(copy),
    ) { getInt(0) != 0 }.singleOrNull() == true

    suspend fun saveStateSchema(copy: String, original: StateSchema, next: StateSchema) = write { db ->
        db.transaction {
            if (!readStateEnabled(this, copy)) return@transaction "请先开启高级记忆"
            if(hasGeneratedAttempt(copy)) return@transaction "请先等待或停止正在生成的角色状态"
            val current = readState(this, copy)
            when {
                current.schema != original -> "框架已更新，请重新打开后编辑"
                !StateStore.saveSchema(this, copy, current, next) -> "已有值的字段请先清空，再切换范围或类型"
                else -> null
            }
        }
    }

    suspend fun saveState(copy: String, thread: String?, recall: Boolean, proposed: StateCommit,
        manual: Boolean = false,
    ) = write { db ->
        db.transaction {
            if (!manual && !readStateEnabled(this, copy)) return@transaction "请先开启自动角色记忆"
            if(hasGeneratedAttempt(copy)) return@transaction "请先等待或停止正在生成的角色状态"
            val latest = newestThread(this, copy)
            // 首轮还未生成时暂存，避免手动校正串到其他章节。
            val problem = CreativeStoryState.problem(readStoryState(this, copy, thread, recall), proposed)
                ?: if (thread != null && thread == latest) writeLiveState(this, copy, proposed).first else null
            if (problem == null) {
                val anchor=thread?.let{ source->queryList("""SELECT MAX(id) FROM messages
                    WHERE thread_id=? AND role='assistant' AND complete=1""",arrayOf(source)){
                    if(isNull(0)) null else getLong(0)
                }.single()}
                CreativeStoryState.record(this, copy, thread, null, proposed,pending=thread==null,
                    historyAnchor=anchor)
            }
            problem
        }
    }

    private fun SQLiteDatabase.attachPending(copy:String,thread:String,attempt:String?=null) {
        update("creative_story_state",values("thread_id" to thread,"pending" to 0),
            "copy_id=? AND pending=1 AND snapshot_attempt IS NULL",arrayOf(copy))
        if(attempt!=null)update("creative_story_state",values("thread_id" to thread,"pending" to 0),
            "copy_id=? AND pending=1 AND snapshot_attempt=?",arrayOf(copy,attempt))
    }

    private fun readState(db: SQLiteDatabase, copy: String) = StateStore.read(db, copy, readMemoryFrame(db, copy))

    private fun readStoryState(db: SQLiteDatabase, copy: String, thread: String?, recall: Boolean) =
        CreativeStoryState.read(db, copy, thread, recall, readState(db, copy))

    private fun newestThread(db: SQLiteDatabase, copy: String) = db.queryList(
        "SELECT id FROM threads WHERE copy_id=? ORDER BY story_order DESC LIMIT 1", arrayOf(copy),
    ) { getString(0) }.singleOrNull()

    private fun writeLiveState(db: SQLiteDatabase, copy: String, proposed: StateCommit): Pair<String?, List<StateWrite>> {
        // 继续保存最新章的状态镜像，供旧版记录和已有撤回逻辑使用。
        val live = readState(db, copy)
        val owners = live.owners.associateBy { it.id }
        val writes = proposed.writes.mapNotNull { write ->
            owners[write.owner.id]?.takeIf { it.snapshot.json != write.next }?.let { StateWrite(it, write.next) }
        }
        val problem = StateStore.commit(db, live, StateCommit(proposed.schema, writes))
        return problem to writes.takeIf { problem == null }.orEmpty()
    }

    /** Only explicitly attributed dialogue/participation, within the selected copy and cutoff. */
    suspend fun personalCreativeEvidence(copy: String, thread: String?, role: CreativeCharacter): List<String> = read { db ->
        db.queryList(
            """SELECT r.body FROM character_interactions ci JOIN creative_characters c ON c.id=ci.character_id
                JOIN messages r ON r.id=ci.reply_id JOIN threads t ON t.id=r.thread_id
                WHERE c.copy_id=? AND c.id=? AND t.copy_id=c.copy_id AND r.complete=1 AND
                t.story_order<=COALESCE((SELECT story_order FROM threads WHERE copy_id=c.copy_id AND id=?),9223372036854775807)
                ORDER BY t.story_order DESC,r.id DESC LIMIT 12""",
            arrayOf(copy, role.id, thread.orEmpty()),
        ) { getString(0) }.mapNotNull { body ->
            body.lineSequence().filter { line ->
                line.contains(role.name + "：") || line.contains(role.name + ":") ||
                    line.contains(role.name + "说") || line.contains(role.name + "回答")
            }.firstOrNull()
        }.take(5).asReversed()
    }

    suspend fun deleteCharacter(copy: String, id: String) = write { db ->
        db.delete("creative_characters", "copy_id=? AND id=?", arrayOf(copy, id))
        Unit
    }

    suspend fun editor(copy: String) = read { db ->
        db.queryList(
            "SELECT editor_thread,draft,split_input,scene_draft,dialogue_draft FROM copies WHERE id=?", arrayOf(copy),
        ) {
            LocalAiEditor(getString(0), getString(1), CreativeInput(getInt(2) != 0, getString(3), getString(4)))
        }.single()
    }

    suspend fun saveEditor(copy: String, editor: LocalAiEditor) = editorWrites.withLock {
        write { db -> updateEditor(db, copy, editor) }
    }

    private fun updateEditor(db: SQLiteDatabase, copy: String, editor: LocalAiEditor) {
        db.update(
            "copies", values(
                "editor_thread" to editor.thread, "draft" to editor.draft,
                "split_input" to if (editor.creativeInput.split) 1 else 0,
                "scene_draft" to editor.creativeInput.scene, "dialogue_draft" to editor.creativeInput.dialogue,
            ),
            "id=?", arrayOf(copy),
        )
    }

    suspend fun threads(copy: String) = read { db ->
        // 目录位置随创建固定，撤回第一轮后重新发送也保持原顺序。
        db.queryList("SELECT t.id,t.title FROM threads t WHERE t.copy_id=? ORDER BY t.story_order", arrayOf(copy)) {
            AiThread(getString(0), getString(1))
        }
    }

    suspend fun storyChapters(copy: String) = read { db -> storyChapters(db, copy) }

    private fun storyChapters(db: SQLiteDatabase, copy: String): List<StoryChapter> {
        val reset=db.overviewReset()
        return db.queryList(
            """SELECT t.id,t.title,COALESCE(($LATEST_STORY_TURN),0),
                      COALESCE(s.through,0),COALESCE(s.overview,''),COALESCE(s.total_key,''),
                      COALESCE(s.total,''),COALESCE(s.failure,''),
                      (SELECT COUNT(*) FROM messages a WHERE a.thread_id=t.id AND a.role='assistant' AND a.complete=1 AND a.id>${reset.messageFloor}),
                      (SELECT COUNT(*) FROM messages a WHERE a.thread_id=t.id AND a.role='assistant' AND a.complete=1 AND a.id<=s.through AND a.id>${reset.messageFloor}),
                      (SELECT COUNT(*) FROM messages a WHERE a.thread_id=t.id AND a.role='assistant' AND a.complete=0)
               FROM threads t LEFT JOIN creative_story_memory s ON s.thread_id=t.id
               WHERE t.copy_id=? ORDER BY t.story_order""", arrayOf(copy),
        ) { StoryChapter(AiThread(getString(0), getString(1)), getLong(2), getLong(3), normalizePlotSummary(getString(4)), getString(5),
            normalizePlotSummary(getString(6)), getString(7), getInt(8), getInt(9), getInt(10),reset) }
    }

    /** Only the latest version-valid saved whole-plot overview. This is read-only. */
    internal fun mainlineContext(db:SQLiteDatabase,copy:String):String=mainlineContext(db,copy,null)
    internal fun mainlineContextForModel(db:SQLiteDatabase,copy:String):String =
        if(db.queryList("SELECT auto_overview FROM copies WHERE id=?",arrayOf(copy)){getInt(0)!=0}.singleOrNull()==true)
            mainlineContext(db,copy,null) else ""

    // Pin both summaries once per send. A background update must not change
    // the context between planning, writing and recording the reference.
    suspend fun turnOverviews(copy: String, thread: String?, recall: Boolean, manuscript: Boolean,
        resetVersion: Long): TurnOverviews = read { db ->
        db.transaction {
            val reset = overviewReset()
            if (reset.version != resetVersion) throw ApiError(409, "剧情概要已清空，请重新发送。")
            if (queryList("SELECT auto_overview FROM copies WHERE id=?", arrayOf(copy)) {
                    getInt(0) != 0
                }.singleOrNull() != true) return@transaction TurnOverviews.disabled
            val chapters = storyChapters(this, copy)
            val current = chapters.singleOrNull { it.thread.id == thread }
            if (thread != null && current == null) throw ApiError(409, "当前会话已不存在。")
            val session = if (current == null ||
                current.through <= reset.messageFloor || current.through > current.latest ||
                !validChapterOverview(current.overview)) "" else {
                if (current.overviewCurrent) current.overview
                else "已保存到上次整理进度，后续以最近正文为准。\n" + current.overview
            }
            val early = if (thread != null) readCheckpoint(copy, thread).text
                .takeUnless { it == current?.overview }.orEmpty() else ""
            val plot = plotVersion(copy)
            val latest = thread == null || chapters.lastOrNull()?.thread?.id == thread
            val shared = latest && !manuscript && recall
            // A whole-plot snapshot can also be used with cross-chat recall off
            // when every contributing turn belongs to this very conversation.
            val single = !shared && thread != null && plot.total.isNotBlank() && queryList(
                """SELECT 1 FROM plot_turn WHERE copy_id=? AND seq>? AND seq<=?
                    AND (kind<>0 OR scope<>?) LIMIT 1""",
                arrayOf(copy, plot.floor.toString(), plot.through.toString(), thread.orEmpty())
            ) { true }.isEmpty()
            // The latest global total may already include a later chapter. Use
            // the last stored total before that chapter first entered the plot.
            val prefix = if (!shared && !single && recall)
                queryList("""SELECT p.seq,p.total FROM plot_step p WHERE p.copy_id=? AND p.seq>?
                    AND p.seq<COALESCE((SELECT MIN(q.seq) FROM plot_turn q
                        LEFT JOIN threads t ON q.scope=t.id AND q.copy_id=t.copy_id AND q.kind=0
                        WHERE q.copy_id=p.copy_id AND q.seq>? AND (q.kind<>0 OR t.id IS NULL OR
                        t.story_order>(SELECT story_order FROM threads WHERE copy_id=p.copy_id AND id=?))),
                        9223372036854775807) ORDER BY p.seq DESC LIMIT 1""",
                    arrayOf(copy, plot.floor.toString(), plot.floor.toString(), thread.orEmpty())) {
                    getLong(0) to normalizePlotSummary(getString(1))
                }.singleOrNull() else null
            val whole = if (shared || single) mainlineContext(this, copy, plot) else prefix?.second.orEmpty()
            val story = when {
                whole.isNotBlank() -> StoryMemoryUse(AiThread("shared:$copy", "本副本已整理剧情"),
                    whole, "shared:${plot.epoch}:${prefix?.first ?: plot.through}")
                shared || !recall -> null
                else -> {
                    // Older chapters may not inherit later plot events. Keep the most
                    // recent saved prefix up to this chapter, even when later data exists.
                    val eligible = if (thread == null) chapters else chapters.takeWhile { it.thread.id != thread } + listOfNotNull(current)
                    val total = latestSavedFullOverview(eligible)
                    eligible.lastOrNull { total.isNotBlank() && it.total == total && storyMemoryStatus(eligible, it.thread.id)?.totalCurrent == true }
                        ?.let { StoryMemoryUse(it.thread, total, it.totalKey) }
                }
            }
            val pendingFull = !plot.current && shared
            val pendingSession = !plot.current && thread != null && queryList(
                "SELECT 1 FROM plot_turn WHERE copy_id=? AND kind=0 AND scope=? AND seq>? LIMIT 1",
                arrayOf(copy, thread, plot.through.toString())
            ) { true }.isNotEmpty()
            val reason = when {
                story != null || session.isNotBlank() || early.isNotBlank() -> ""
                pendingFull || pendingSession -> plotCoverage(copy).issue?.let { "上次整理未完成。${it.label}可在「剧情概要」中重试。" }
                    ?: "发送时，相关剧情还没有整理成可用的概要。"
                !recall && plot.total.isNotBlank() -> "全文概要包含其他会话，发送时未开启「记住副本内其他会话」，当前会话也没有可用概要。"
                plot.head == plot.floor -> "发送时还没有可整理的完整剧情。首份概要会在正文完成后整理。"
                else -> "发送时没有适用于当前会话和章节进度的概要。"
            }
            TurnOverviews(story, session, early, pendingFull, pendingSession, reason)
        }
    }

    private fun mainlineContext(db: SQLiteDatabase, copy: String, known:PlotVersion?): String {
        if (db.version >= 23) {
            val plot=known ?: db.plotVersion(copy)
            if (plot.total.isNotBlank()) return if(plot.current) plot.total else "已保存至上次整理进度（有新剧情待合并）：\n"+plot.total
            if(plot.floor>0) return ""
            // Historical whole-plot headers exist on v22. Only use their own validated chapter chain;
            // after a destructive edit, an earlier saved result must never resurrect removed evidence.
            if(db.queryList("SELECT unsafe_legacy FROM plot_revision WHERE copy_id=?",arrayOf(copy)){getInt(0)!=0}.firstOrNull()==true) return ""
            val legacy=latestSavedFullOverview(storyChapters(db,copy))
            return if(legacy.isNotBlank() && !plot.current) "原主线已保存概要（跨线路尚未合并）：\n"+legacy else legacy
        }
        return latestSavedFullOverview(storyChapters(db,copy))
    }

    suspend fun storyTranscript(copy: String, thread: String, after: Long, through: Long, budget: Int) = read { db ->
        // Keep batching by complete turn and the same thread/copy/cutoff. Separate row reads
        // avoid putting two potentially large SQLite text values in a single CursorWindow record.
        val ids=db.queryList(
            """SELECT a.id,(SELECT MAX(m.id) FROM messages m WHERE m.thread_id=t.id
                   AND m.role='user' AND m.id<a.id) FROM threads t JOIN messages a ON a.thread_id=t.id
               WHERE t.copy_id=? AND t.id=? AND a.id>? AND a.id<=? AND a.role='assistant' AND a.complete=1
               ORDER BY a.id LIMIT 6""",arrayOf(copy,thread,after.toString(),through.toString())
        ){ getLong(0) to (if(isNull(1))null else getLong(1)) }
        if(ids.isEmpty())null else {
            fun body(id:Long)=db.queryList("SELECT body FROM messages WHERE id=? AND thread_id=?",arrayOf(id.toString(),thread)){getString(0)}.singleOrNull()
            val transcript=buildString {
                for((answer,question) in ids) {
                    question?.let(::body)?.let { appendLine("用户").appendLine(it) }
                    appendLine("正文").appendLine(requireNotNull(body(answer)))
                }
            }
            StoryTranscriptBatch(ids.last().first,transcript)
        }
    }

    suspend fun saveStoryOverview(copy: String, thread: String, expected: Long, through: Long, text: String, resetVersion:Long=0) =
        saveStoryMemory(copy, thread, expected, resetVersion, values("through" to through, "overview" to normalizePlotSummary(text), "failure" to ""))

    suspend fun saveStoryTotal(copy: String, thread: String, expected: Long, version: String, text: String, resetVersion:Long=0) =
        saveStoryMemory(copy, thread, expected, resetVersion, values("total_key" to version, "total" to normalizePlotSummary(text), "failure" to ""))

    private suspend fun saveStoryMemory(copy: String, thread: String, expected: Long, resetVersion:Long, edits: ContentValues) = write { db ->
        db.transaction {
            val current = queryList("SELECT ($LATEST_STORY_TURN) FROM threads t WHERE t.copy_id=? AND t.id=?",
                arrayOf(copy, thread)) { getLong(0) }.singleOrNull()
            if (current != expected || overviewReset().version!=resetVersion ||
                queryList("SELECT auto_overview FROM copies WHERE id=?",arrayOf(copy)){getInt(0)!=0}.singleOrNull()!=true) return@transaction false
            insertWithOnConflict("creative_story_memory", null, values("thread_id" to thread), SQLiteDatabase.CONFLICT_IGNORE)
            update("creative_story_memory", edits, "thread_id=?", arrayOf(thread)) == 1
        }
    }

    suspend fun saveStoryFailure(copy: String, thread: String, expected: Long, message: String, resetVersion:Long=0) =
        saveStoryMemory(copy, thread, expected, resetVersion, values("failure" to message))

    suspend fun usedPlot(copy:String,thread:String) = read { it.readUsedPlot(copy,thread) }

    suspend fun storyUsed(copy: String, thread: String) = read { db ->
        db.queryList(
            """SELECT s.source_id,s.title,s.body,s.version FROM creative_story_used s
               JOIN threads t ON t.id=s.thread_id WHERE t.copy_id=? AND t.id=?""", arrayOf(copy, thread),
        ) { StoryMemoryUse(AiThread(getString(0), getString(1)), getString(2), getString(3)) }.singleOrNull()
    }

    suspend fun renameThread(copy: String, thread: String, title: String) = write { db ->
        db.update("threads", values("title" to title), "copy_id=? AND id=?", arrayOf(copy, thread)) == 1
    }

    suspend fun history(copy: String, thread: String) = read { db ->
        // 新记录可精确关联请求。旧版回复保留按前一条用户输入定位的兼容路径。
        db.queryList(
            """SELECT m.role,m.body,s.problem,m.id,
                      CASE WHEN m.role='assistant' THEN COALESCE(s.input_id,
                          (SELECT MAX(q.id) FROM messages q WHERE q.thread_id=m.thread_id AND q.role='user' AND q.id<m.id))
                      END,m.complete,m.input_split FROM messages m JOIN threads t ON t.id=m.thread_id
               LEFT JOIN creative_state_turns s ON s.reply_id=m.id
               WHERE t.copy_id=? AND t.id=? ORDER BY m.id""", arrayOf(copy, thread),
        ) { AiMessage(getString(0), getString(1), getString(2), getLong(3), if (isNull(4)) null else getLong(4), getInt(5) != 0,
            splitInput = if (isNull(6)) null else getInt(6) != 0) }
    }

    suspend fun rollback(
        copy: String, thread: String, target: Long, expectedTail: Long, editor: LocalAiEditor, recall: Boolean,
        replacement: CreativeInput? = null,
    ) = write { db ->
        db.transaction {
            // 以用户消息 ID 锁定回合，重复发送相同文字也能选中正确的切点。
            val input = queryList(
                """SELECT m.body,m.input_split FROM messages m JOIN threads t ON t.id=m.thread_id
                    WHERE t.copy_id=? AND t.id=? AND m.id=? AND m.role='user'
                    AND (SELECT MAX(id) FROM messages WHERE thread_id=t.id)=CAST(? AS INTEGER)""",
                arrayOf(copy, thread, target.toString(), expectedTail.toString()),
            ) { CreativeRollbackInput(getString(0), if (isNull(1)) null else getInt(1) != 0) }.singleOrNull()
                ?: throw ApiError(409, "对话已更新，请重新打开后再回滚")
            val split = input.split ?: isSplitCreativeMessage(input.body)
            if ((split && editor.creativeInput.hasText) || (!split && editor.draft.isNotBlank())) {
                throw ApiError(409, "请先处理原输入模式里的草稿，再回滚这轮")
            }
            val cutoff = target.toString()
            // 删除本会话后缀会同步清掉绑定在消息上的状态变化和互动。按剩下的剧情刷新状态镜像。
            delete("creative_generated_state_attempts","copy_id=?",arrayOf(copy))
            HistoryState.invalidate(this,copy,thread,target)
            delete("messages", "thread_id=? AND id>=?", arrayOf(thread, cutoff))
            val current = readStoryState(this, copy, newestThread(this, copy), recall)
            val mirror = StateCommit(current.schema, current.owners.map { StateWrite(it, it.snapshot.json) })
            writeLiveState(this, copy, mirror).first?.let { throw ApiError(409, it) }
            delete("reply_references", "thread_id=?", arrayOf(thread))
            delete("creative_story_used", "thread_id=?", arrayOf(thread))
            delete("creative_story_memory", "thread_id=? AND through>=?", arrayOf(thread, cutoff))
            // 后续会话的单章概要仍有效。清除依赖旧前文的全文总结，等待用新时间线重写。
            update("creative_story_memory", values("total_key" to "", "total" to "", "failure" to ""),
                """thread_id IN (SELECT id FROM threads WHERE copy_id=? AND story_order>=
                    (SELECT story_order FROM threads WHERE copy_id=? AND id=?))""", arrayOf(copy, copy, thread))
            update("threads", values("summary" to "", "through" to 0, "attempted" to 0),
                "id=? AND through>=?", arrayOf(thread, cutoff))
            update("threads", values("attempted" to 0), "id=? AND attempted>=?", arrayOf(thread, cutoff))
            // Commit the edited retry draft together with the history cut; a crash cannot resurrect the old input.
            val restored = if (replacement != null) editor.copy(creativeInput = replacement)
            else if (split) editor.copy(creativeInput = restoreCreativeInput(input.body)) else {
                editor.copy(draft = input.body, creativeInput = editor.creativeInput.copy(split = false))
            }.copy(thread = thread)
            updateEditor(this, copy, restored)
            restored
        }
    }

    suspend fun removeThread(copy: String, thread: String) = write { db ->
        db.transaction {
            delete("creative_generated_state_attempts","copy_id=?",arrayOf(copy))
            HistoryState.invalidate(this,copy,thread)
            delete("threads", "copy_id=? AND id=?", arrayOf(copy, thread))
            val recall=queryList("SELECT recall FROM copies WHERE id=?",arrayOf(copy)){getInt(0)!=0}.singleOrNull()
            if(recall!=null){
                val current=readStoryState(this,copy,newestThread(this,copy),recall)
                val mirror=StateCommit(current.schema,current.owners.map{StateWrite(it,it.snapshot.json)})
                writeLiveState(this,copy,mirror).first?.let{throw ApiError(409,it)}
            }
            update(
                "copies", values("editor_thread" to null, "draft" to "", "scene_draft" to "", "dialogue_draft" to ""),
                "id=? AND editor_thread=?", arrayOf(copy, thread),
            )
        }
        Unit
    }

    suspend fun checkpoint(copy: String, thread: String) = read { db ->
        db.readCheckpoint(copy, thread)
    }

    private fun SQLiteDatabase.readCheckpoint(copy: String, thread: String): CreativeCheckpoint =
        queryList(
            """SELECT t.summary,t.through,t.attempted, EXISTS(SELECT 1 FROM messages m
                WHERE m.thread_id=t.id AND m.id=t.through AND m.role='assistant' AND $CONFIRMED_TURN)
                FROM threads t WHERE t.copy_id=? AND t.id=?""", arrayOf(copy, thread),
        ) { CreativeCheckpoint(getString(0), getLong(1), getLong(2)).validated(getInt(3) != 0) }.single()

    suspend fun recent(copy: String, thread: String, through: Long) = read { db ->
        db.queryList(
            """SELECT m.id,m.role,m.body,m.complete,m.input_split FROM messages m JOIN threads t ON t.id=m.thread_id
               WHERE t.copy_id=? AND t.id=? AND m.id>? AND $COMPLETE_TURN ORDER BY m.id DESC""",
            arrayOf(copy, thread, through.toString()),
        ) { creativeMessage().copy(splitInput = !isNull(4) && getInt(4) == 1) }.asReversed()
    }

    suspend fun older(copy: String, thread: String, through: Long, before: Long) = read { db ->
        db.queryList(
            """SELECT m.id,m.role,m.body,m.complete FROM messages m JOIN threads t ON t.id=m.thread_id
               WHERE t.copy_id=? AND t.id=? AND m.id>? AND m.id<? AND $CONFIRMED_TURN ORDER BY m.id LIMIT 160""",
            arrayOf(copy, thread, through.toString(), before.toString()), Cursor::creativeMessage,
        )
    }

    suspend fun saveCheckpoint(copy: String, thread: String, checkpoint: CreativeCheckpoint, resetVersion:Long=0) = write { db ->
        db.transaction {
            if(overviewReset().version!=resetVersion) return@transaction
            if(queryList("SELECT auto_overview FROM copies WHERE id=?",arrayOf(copy)){getInt(0)!=0}.singleOrNull()!=true) return@transaction
            update("threads", values("summary" to checkpoint.text, "through" to checkpoint.through, "attempted" to checkpoint.attempted),
                "copy_id=? AND id=?", arrayOf(copy, thread))
        }
    }

    suspend fun chapterEnding(copy: String, thread: String) = read { db ->
        db.queryList(
            """SELECT m.id,m.role,m.body,m.complete FROM messages m JOIN threads t ON t.id=m.thread_id
               WHERE t.copy_id=? AND t.id=? AND m.complete=1 AND $CONFIRMED_TURN ORDER BY m.id DESC LIMIT 3""",
            arrayOf(copy, thread), Cursor::creativeMessage,
        ).asReversed()
    }

    suspend fun chapterOpening(copy: String, thread: String) = read { db ->
        db.queryList(
            """SELECT m.id,m.role,m.body,m.complete FROM messages m JOIN threads t ON t.id=m.thread_id
               WHERE t.copy_id=? AND t.id=? AND m.role='user' AND $CONFIRMED_TURN ORDER BY m.id LIMIT 1""",
            arrayOf(copy, thread), Cursor::creativeMessage,
        ).firstOrNull()
    }

    suspend fun references(copy: String, thread: String) = read { db ->
        db.queryList(
            """SELECT source.id,source.title,r.snippet FROM reply_references r
               JOIN threads t ON t.id=r.thread_id JOIN threads source ON source.id=r.source_id
               WHERE t.copy_id=? AND t.id=? AND source.copy_id=t.copy_id ORDER BY r.position""",
            arrayOf(copy, thread),
        ) { CreativeReference(AiThread(getString(0), getString(1)), getString(2)) }
    }

    suspend fun matches(
        copy: String, thread: String?, before: Long, recall: Boolean, terms: List<String>,
    ): List<CreativeMatch> {
        if (terms.isEmpty()) return emptyList()
        // 旧章节正文可能来自 AI，检索完整回复；同分时优先引用用户写下的内容。
        val hits = terms.joinToString(" + ") { "(instr(lower(m.body),?)>0)" }
        return read { db ->
            db.queryList(
                """SELECT m.id,m.role,m.body,m.complete,t.id,t.title,($hits) AS hits
                   FROM threads t JOIN messages m ON t.id=m.thread_id
                   WHERE t.copy_id=? AND m.complete=1 AND $CONFIRMED_TURN AND
                   ((t.id=? AND m.id<?) OR (?='1' AND t.story_order<COALESCE(
                       (SELECT story_order FROM threads WHERE copy_id=t.copy_id AND id=?), 9223372036854775807)))
                   AND hits>0 ORDER BY hits DESC,(m.role='user') DESC,m.id DESC LIMIT 32""",
                (terms + listOf(copy, thread.orEmpty(), before.toString(),
                    if (recall) "1" else "0", thread.orEmpty())).toTypedArray(),
            ) { CreativeMatch(AiThread(getString(4), getString(5)), creativeMessage()) }
        }
    }

    // Both model stages use the same authorized snapshot, without holding a database lock during inference.
    private fun SQLiteDatabase.currentPlanContext(copy: String, guard: StatePlanGuard): Boolean {
        val options = queryList("SELECT recall,auto_overview FROM copies WHERE id=?",arrayOf(copy)) {
            (getInt(0)!=0) to (getInt(1)!=0)
        }.singleOrNull()
        return options == (guard.recall to guard.summariesEnabled) && activeCycle(this,copy)==guard.cycle &&
            activeCreativeCopy()?.id==guard.selectedCopy &&
            overviewReset().version==guard.overviewVersion && contactDeletionRevision(copy)==guard.contactRevision
    }

    private fun SQLiteDatabase.requirePlanCurrent(copy: String, thread: String?, guard: StatePlanGuard) {
        if (!currentPlanContext(copy,guard) || tail(copy,thread)!=guard.tail ||
            readStoryState(this,copy,thread,guard.recall)!=guard.baseline)
            throw ApiError(409,"角色状态、会话或记忆设定已变化，请重新发送。")
    }

    suspend fun ensurePlanCurrent(copy: String, thread: String?, guard: StatePlanGuard) = read { db ->
        db.transaction { requirePlanCurrent(copy,thread,guard) }
    }

    private fun SQLiteDatabase.hasGeneratedAttempt(copy:String):Boolean =
        queryList("SELECT id FROM creative_generated_state_attempts WHERE copy_id=?",arrayOf(copy)){getString(0)}.isNotEmpty()

    /** Only completed, authorized story and actual saved role settings; never the current draft. */
    private fun SQLiteDatabase.generatedWork(copy:String,thread:String?,guard:StatePlanGuard):GeneratedStateWork {
        val boundary=queryList("SELECT memory_after FROM copies WHERE id=?",arrayOf(copy)){
            if(isNull(0)) null else getLong(0)
        }.single()
        val roles=queryList("SELECT name,profile FROM creative_characters WHERE copy_id=? ORDER BY rowid",arrayOf(copy)){
            JSONObject().put("target","角色:"+getString(0)).put("name",getString(0)).put("profile",getString(1))
        }
        val rows=queryList("""SELECT t.id,t.title,m.id,m.role,m.body,m.complete,m.input_split
            FROM threads t JOIN messages m ON m.thread_id=t.id
            WHERE t.copy_id=? AND (t.id=? OR (?='1' AND t.story_order<COALESCE(
                (SELECT story_order FROM threads WHERE copy_id=t.copy_id AND id=?),9223372036854775807)))
            AND m.id>CAST(? AS INTEGER) ORDER BY t.story_order,m.id""",
            arrayOf(copy,thread.orEmpty(),if(guard.recall)"1" else "0",thread.orEmpty(),(boundary?:0L).toString())){
            Triple(getString(0),getString(1),CreativeMessage(getLong(2),getString(3),getString(4),getInt(5)!=0,
                if(isNull(6)) isSplitCreativeMessage(getString(4)) else getInt(6)!=0))
        }
        val turns=rows.groupBy{it.first}.values.flatMap{chapter->
            creativeTurns(chapter.map{it.third}).mapNotNull{(user,body)->
                val clean=QuickNarrativeOutput(legacy=true).let{it.accept(body.text)+it.finish()}
                if(clean.isBlank()) null else {
                    val input=if(user.splitInput)restoreCreativeInput(user.text) else CreativeInput(scene=user.text)
                    JSONObject().put("chapter",chapter.first().second).put("replyId",body.id)
                        .put("userScene",input.scene).put("userSpeech",input.dialogue).put("assistantReply",clean)
                }
            }
        }
        val payload=JSONObject().put("roles",JSONArray(roles))
        val world=queryList("SELECT prompt FROM copies WHERE id=?",arrayOf(copy)){getString(0)}.single()
        if(world.isNotBlank())payload.put("world",world)
        payload.put("completedTurns",JSONArray(turns))
        val basis=payload.toString()
        if (guard.summariesEnabled) guard.reference.attachTo(payload)
        return GeneratedStateWork(guard.baseline,payload.toString(),basis)
    }

    suspend fun prepareGeneratedState(copy:String,thread:String?,guard:StatePlanGuard)=read{db->
        db.transaction {
            requirePlanCurrent(copy,thread,guard)
            if(hasGeneratedAttempt(copy))throw ApiError(409,"请先等待或停止正在生成的角色状态")
            generatedWork(copy,thread,guard)
        }
    }

    suspend fun stageGeneratedState(copy:String,thread:String?,guard:StatePlanGuard,
        work:GeneratedStateWork,changes:List<StatePlanChange>,offstage:Set<String> = emptySet()):GeneratedStateAttempt=write{db->
        db.transaction {
            requirePlanCurrent(copy,thread,guard)
            if(hasGeneratedAttempt(copy) || generatedWork(copy,thread,guard)!=work)
                throw ApiError(409,"角色设定、已完成剧情或记忆设定已变化，请重新发送。")
            val active = guard.baseline.onStage(offstage)
            val commit=prepareCurrentStateCommit(active,changes,fullSnapshot=true)
            commit.problem?.let{throw ApiError(422,"角色状态生成未通过校验（$it），本轮尚未发送正文；输入已保留。")}
            val id=UUID.randomUUID().toString()
            insertOrThrow("creative_generated_state_attempts",null,values("id" to id,"copy_id" to copy,"thread_id" to thread))
            CreativeStoryState.record(this,copy,thread,null,commit,pending=thread==null,snapshotAttempt=id)
            // The archive UI and prose share the same chapter-scoped readback.
            // Only the legacy cross-chapter mirror waits for a completed reply.
            val actual=readStoryState(this,copy,thread,guard.recall)
            val written = commit.writes.associate { it.owner.id to it.next }
            val persisted = actual.owners.associateBy { it.id }
            val complete = active.owners.all { owner ->
                val stored = persisted[owner.id] ?: return@all false
                val data = JSONObject(stored.snapshot.json)
                val expected = JSONObject(written[owner.id] ?: owner.snapshot.json)
                guard.baseline.schema.fields.all { field ->
                    val value = data.stateValue(field.path)
                    field.scope != owner.scope || field.locked ||
                        (concreteStateValue(value) && sameStateValue(value, expected.stateValue(field.path)))
                }
            }
            if (!complete) throw ApiError(409, "角色状态未完整写入，本轮尚未发送正文；输入已保留。")
            GeneratedStateAttempt(id,guard.copy(baseline=actual),commit.writes.size,work.basis,offstage)
        }
    }

    private fun SQLiteDatabase.generatedAttemptCurrent(copy:String,attempt:GeneratedStateAttempt,thread:String?,input:Long?=null):Boolean =
        queryList("""SELECT thread_id,input_id FROM creative_generated_state_attempts WHERE copy_id=? AND id=?""",
            arrayOf(copy,attempt.id)){getString(0) to if(isNull(1))null else getLong(1)}
            .singleOrNull()==(thread to input)

    suspend fun ensureGeneratedState(copy:String,thread:String?,attempt:GeneratedStateAttempt)=read{db->
        db.transaction {
            requirePlanCurrent(copy,thread,attempt.guard)
            if(!generatedAttemptCurrent(copy,attempt,thread) || generatedWork(copy,thread,attempt.guard).basis!=attempt.basis)
                throw ApiError(409,"角色状态或其剧情资料已变化，请重新发送。")
        }
    }

    // Both ordinary sends and accepted previews use the same history links and live mirror.
    private fun SQLiteDatabase.confirmGeneratedState(copy: String, reply: Long, generated: GeneratedStateAttempt) {
        val sources = JSONObject(generated.basis).getJSONArray("completedTurns")
        val replies = (0 until sources.length()).map { sources.getJSONObject(it).getLong("replyId") }.toSet()
        val batch = if (generated.changed > 0) HistoryState.linkGenerated(this, copy, reply, replies) else null
        val count = update("creative_story_state", values("reply_id" to reply, "history_anchor" to reply,
            "snapshot_attempt" to null, "pending" to 0, "history_batch" to batch),
            "copy_id=? AND snapshot_attempt=?", arrayOf(copy, generated.id))
        if (count != generated.changed) throw ApiError(409, "本轮角色状态未完整保存。")
        delete("creative_generated_state_attempts", "copy_id=? AND id=?", arrayOf(copy, generated.id))
        val actual = readStoryState(this, copy, newestThread(this, copy), generated.guard.recall)
        val mirror = StateCommit(actual.schema, actual.owners.map { StateWrite(it, it.snapshot.json) })
        writeLiveState(this, copy, mirror).first?.let { throw ApiError(409, it) }
    }

    suspend fun abandonGeneratedState(copy:String,id:String)=write{db->
        db.delete("creative_generated_state_attempts","copy_id=? AND id=?",arrayOf(copy,id));Unit
    }

    suspend fun startReply(
        copy: String, existing: String?, question: String, split: Boolean, references: List<CreativeReference>,
        story: StoryMemoryUse?, keepDraft: Boolean, earlyOverview:String = "", resetVersion:Long?=null,
        planning: StatePlanGuard? = null,
        generated:GeneratedStateAttempt?=null, sessionOverview:String="", skipReason:String="",
    ) = write { db ->
        db.transaction {
            planning?.let { requirePlanCurrent(copy,existing,it) }
            generated?.let {
                requirePlanCurrent(copy,existing,it.guard)
                if(!generatedAttemptCurrent(copy,it,existing) || generatedWork(copy,existing,it.guard).basis!=it.basis)
                    throw ApiError(409,"角色状态或其剧情资料已变化，请重新发送。")
            }
            val id = existing ?: UUID.randomUUID().toString()
            if (existing == null) {
                // 新编号与首条消息一起提交，续写、改名和删除都不会消耗编号。
                val number = queryList("SELECT next_thread_number FROM copies WHERE id=?", arrayOf(copy)) {
                    getLong(0)
                }.single()
                insertOrThrow(
                    "threads", null, values(
                        "id" to id, "copy_id" to copy, "title" to number.toString(),
                        "updated" to System.currentTimeMillis(), "story_order" to (number + 1),
                    ),
                )
                update("copies", values("next_thread_number" to number + 1), "id=?", arrayOf(copy))
            }
            if (existing == null) attachPending(copy,id,generated?.id)
            if(resetVersion!=null && overviewReset().version!=resetVersion)
                throw ApiError(409,"剧情概要已清空，请重新发送")
            val inputId = appendMessage(this, copy, id, "user", question, true, inputSplit = split)
            generated?.let {
                check(update("creative_generated_state_attempts",values("thread_id" to id,"input_id" to inputId),
                    "copy_id=? AND id=?",arrayOf(copy,it.id))==1)
            }
            saveUsedPlot(inputId, story.reference(sessionOverview, earlyOverview), skipReason)
            delete("creative_story_used", "thread_id=?", arrayOf(id))
            if (story != null) insertOrThrow("creative_story_used", null, values(
                "thread_id" to id, "source_id" to story.through.id, "title" to story.through.title,
                "version" to story.version, "body" to story.text,
            ))
            delete("reply_references", "thread_id=?", arrayOf(id))
            references.forEachIndexed { position, reference ->
                execSQL(
                    """INSERT INTO reply_references(thread_id,source_id,position,snippet)
                       SELECT ?,id,?,? FROM threads WHERE id=? AND copy_id=?""",
                    arrayOf<Any>(id, position, reference.snippet, reference.source.id, copy),
                )
            }
            // 快捷续写只更新会话位置，普通发送清空实际使用的输入模式。
            val editor = values("editor_thread" to id)
            if (!keepDraft) {
                if (split) {
                    editor.put("scene_draft", "")
                    editor.put("dialogue_draft", "")
                } else {
                    editor.put("draft", "")
                }
            }
            update("copies", editor, "id=?", arrayOf(copy))
            CreativeReplyStart(id, inputId)
        }
    }

    suspend fun finishReply(
        copy: String,
        start: CreativeReplyStart,
        text: String,
        complete: Boolean,
        participants: Set<String>,
        state: StateCommit?,
        recall: Boolean,
        expectedCycle: Long? = null,
        planning: StatePlanGuard? = null,
        generated:GeneratedStateAttempt?=null,
    ) = write { db ->
        db.transaction {
            // 同一条用户消息的完成事件只能提交一次。回复和整批状态在同一事务内保存。
            val previous = queryList("SELECT reply_id,changed,problem FROM creative_state_turns WHERE input_id=?",
                arrayOf(start.inputId.toString())) { CreativeReplySave(getLong(0), getInt(1), getString(2)) }.singleOrNull()
            if (previous != null) return@transaction previous
            val cycle = activeCycle(this, copy)
            val tracking = cycle != null && (expectedCycle == null || cycle == expectedCycle)
            val effectiveState = state?.takeIf { tracking }
            var liveWrites = emptyList<StateWrite>()
            val problem = when {
                planning!=null && (!currentPlanContext(copy,planning) || tail(copy,start.threadId)!=start.inputId) ->
                    "角色状态、会话或记忆设定在回复期间已变化，未采用状态计划"
                effectiveState == null -> null
                !complete -> INTERRUPTED_STORY_REPLY
                else -> CreativeStoryState.problem(readStoryState(this, copy, start.threadId, recall), effectiveState)
                    ?: if (start.threadId == newestThread(this, copy)) {
                        writeLiveState(this, copy, effectiveState).let { (problem, writes) ->
                            liveWrites = writes
                            problem
                        }
                    } else null
            }
            val canFinalize=generated!=null && complete && tracking && currentPlanContext(copy,generated.guard) &&
                tail(copy,start.threadId)==start.inputId && generatedAttemptCurrent(copy,generated,start.threadId,start.inputId) &&
                readStoryState(this,copy,start.threadId,recall)==generated.guard.baseline &&
                generatedWork(copy,start.threadId,generated.guard).basis==generated.basis
            val stateConflict = generated != null && complete && !canFinalize
            val finalProblem = problem ?: if (stateConflict)
                "角色状态或上下文已变化，本轮正文仅保留为未完成，未写入角色状态；请重新发送。" else null
            val savedComplete = complete && !stateConflict
            val confirmed = savedComplete && finalProblem == null
            val id = appendMessage(this, copy, start.threadId, "assistant", text, savedComplete)
            val writes = effectiveState?.writes.orEmpty().takeIf { confirmed }.orEmpty()
            var generatedChanged=0
            if(generated!=null){
                if(canFinalize){
                    confirmGeneratedState(copy, id, generated)
                    generatedChanged=generated.changed
                } else delete("creative_generated_state_attempts","copy_id=? AND id=?",arrayOf(copy,generated.id))
            }
            val changed = writes.size + generatedChanged
            insertOrThrow("creative_state_turns", null, values("input_id" to start.inputId, "reply_id" to id,
                "problem" to finalProblem, "changed" to (liveWrites.size+generatedChanged),
                "undo_schema" to effectiveState?.schema?.encode()?.takeIf { liveWrites.isNotEmpty() }))
            StateStore.recordUndo(this, id, liveWrites)
            if (confirmed && effectiveState != null) CreativeStoryState.record(this, copy, start.threadId, id, effectiveState)
            if (confirmed) {
                if (tracking) linkInteractions(this, copy, start.inputId, id, participants)
                recordCreativeNovelTurn(copy, start.inputId, id)
            }
            CreativeReplySave(id,changed,finalProblem)
        }
    }

    private fun linkInteractions(db: SQLiteDatabase, copy: String, inputId: Long, replyId: Long, ids: Set<String>): Int {
        if (ids.isEmpty()) return 0
        val owned = db.queryList("SELECT id FROM creative_characters WHERE copy_id=?", arrayOf(copy)) { getString(0) }
        return owned.count { id ->
            id in ids && db.insertWithOnConflict(
                "character_interactions", null,
                values("character_id" to id, "input_id" to inputId, "reply_id" to replyId),
                SQLiteDatabase.CONFLICT_IGNORE,
            ) != -1L
        }
    }

    private suspend fun <T> read(block: (SQLiteDatabase) -> T): T =
        withContext(Dispatchers.IO) { block(readableDatabase) }

    private suspend fun <T> write(block: (SQLiteDatabase) -> T): T =
        withContext(Dispatchers.IO) { block(writableDatabase) }

    private fun insertCopy(db: SQLiteDatabase, name: String, recall: Boolean = false, selected: Boolean = false): String {
        val id = UUID.randomUUID().toString()
        // 已有数据库的旧列默认值可能仍是 1，所有创建入口均显式关闭高级记忆。
        db.insertOrThrow("copies", null, values(
            "id" to id, "name" to name, "recall" to if (recall) 1 else 0,
            "selected" to if (selected) 1 else 0, "state_enabled" to 0, "auto_overview" to 0,
        ))
        return id
    }

    private fun appendMessage(db: SQLiteDatabase, copy: String, thread: String, role: String, body: String, complete: Boolean,
        inputSplit: Boolean? = null,
    ): Long {
        check(db.update("threads", values("updated" to System.currentTimeMillis()), "copy_id=? AND id=?", arrayOf(copy, thread)) == 1)
        return db.insertOrThrow("messages", null, values("thread_id" to thread, "role" to role, "body" to body,
            "complete" to if (complete) 1 else 0, "input_split" to inputSplit?.let { if (it) 1 else 0 }))
    }
    companion object {
        private const val INTERRUPTED_STORY_REPLY = "回复中断或被截断"
        // Interrupted text remains in history(), but neither half is valid input for a
        // summary, reference, or speaker anchor, even when advanced memory is disabled.
        private const val COMPLETE_TURN = """m.complete=1 AND
            (m.role='assistant' OR (SELECT a.role='assistant' AND a.complete=1 FROM messages a
                WHERE a.thread_id=m.thread_id AND a.id>m.id ORDER BY a.id LIMIT 1))"""
        // 近期原文按正文完整性接续，状态校验失败的回合仍不参与远期关键词召回。
        private const val CONFIRMED_TURN = """$COMPLETE_TURN AND
            NOT EXISTS(SELECT 1 FROM creative_state_turns s WHERE s.problem IS NOT NULL
                AND (s.input_id=m.id OR s.reply_id=m.id))"""
        private const val CHARACTER_INTERACTION_COLUMNS =
            """SELECT c.id,c.name,c.profile,c.current_memory,a.id,t.id,t.title,
                q.id,a.id
               FROM creative_characters c"""
        private const val CHARACTER_INTERACTION_MESSAGES =
            """LEFT JOIN messages a ON a.id=i.reply_id
               LEFT JOIN messages q ON q.id=i.input_id
               LEFT JOIN threads t ON t.id=a.thread_id AND t.copy_id=c.copy_id"""
        private const val CHARACTER_WITH_INTERACTION =
            """$CHARACTER_INTERACTION_COLUMNS
               LEFT JOIN character_interactions i ON i.character_id=c.id AND i.reply_id=(
                   SELECT MAX(reply_id) FROM character_interactions WHERE character_id=c.id
               )
               $CHARACTER_INTERACTION_MESSAGES"""

        private const val LATEST_STORY_TURN =
            "SELECT MAX(a.id) FROM messages a WHERE a.thread_id=t.id AND a.role='assistant' AND a.complete=1"
        private const val LEGACY_DIRECTORY_FROM =
            "FROM threads t LEFT JOIN messages first ON first.id=(SELECT MIN(m.id) FROM messages m WHERE m.thread_id=t.id) " +
                "WHERE t.copy_id=? ORDER BY first.id,t.id"

        private var instance: CreativeStore? = null

        @Synchronized
        fun get(context: Context): CreativeStore =
            instance ?: CreativeStore(context.applicationContext).also { instance = it }
    }
}

private fun <T> SQLiteDatabase.transaction(block: SQLiteDatabase.() -> T): T {
    beginTransaction()
    try {
        val result = block()
        setTransactionSuccessful()
        return result
    } finally {
        endTransaction()
    }
}

private fun Cursor.creativeCharacter(db:SQLiteDatabase):CreativeCharacter {
    val interaction=if(isNull(5))null else {
        val thread=AiThread(getString(5),getString(6))
        fun body(index:Int)=if(isNull(index))"" else db.queryList(
            "SELECT body FROM messages WHERE id=? AND thread_id=?",arrayOf(getLong(index).toString(),thread.id)
        ){getString(0)}.singleOrNull().orEmpty()
        CreativeCharacterInteraction(getLong(4),thread,body(7),body(8))
    }
    return CreativeCharacter(getString(0),getString(1),getString(2),CreativeCharacterMemory.decode(getString(3)),interaction)
}

private fun Cursor.creativeMessage() = CreativeMessage(getLong(0), getString(1), getString(2), getInt(3) != 0)

internal fun <T> SQLiteDatabase.queryList(sql: String, args: Array<String>? = null, row: Cursor.() -> T): List<T> =
    rawQuery(sql, args).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.row()) }
    }

internal fun values(vararg pairs: Pair<String, Any?>) = ContentValues().apply {
    pairs.forEach { (key, value) ->
        when (value) {
            null -> putNull(key)
            is String -> put(key, value)
            is Int -> put(key, value)
            is Long -> put(key, value)
            else -> error("不支持的字段类型")
        }
    }
}

