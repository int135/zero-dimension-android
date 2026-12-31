package com.example.ourworld.feature.ai

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** Index one row per committed turn; visits, private messages, drafts and incomplete turns are excluded. */
internal fun createSharedPlot(db: SQLiteDatabase) {
    createOverviewReset(db)
    db.execSQL("""CREATE TABLE plot_reference(input_id INTEGER PRIMARY KEY REFERENCES messages(id) ON DELETE CASCADE,
        source_label TEXT NOT NULL, full_text TEXT NOT NULL, early_text TEXT NOT NULL)""")
    createSessionReferences(db)
    db.execSQL("""CREATE TABLE plot_turn(seq INTEGER PRIMARY KEY AUTOINCREMENT,copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE,
        kind INTEGER NOT NULL,scope TEXT NOT NULL,question INTEGER,answer INTEGER,tick INTEGER,legacy INTEGER NOT NULL)""")
    db.execSQL("CREATE INDEX plot_turn_copy ON plot_turn(copy_id,seq)")
    db.execSQL("CREATE INDEX plot_turn_scope ON plot_turn(copy_id,kind,scope,seq)")
    db.execSQL("CREATE UNIQUE INDEX plot_turn_answer ON plot_turn(answer)")
    db.execSQL("CREATE INDEX plot_turn_question ON plot_turn(question)")
    db.execSQL("CREATE INDEX plot_turn_event ON plot_turn(copy_id,tick)")
    db.execSQL("""CREATE TABLE plot_step(seq INTEGER PRIMARY KEY REFERENCES plot_turn(seq) ON DELETE CASCADE,
        copy_id TEXT NOT NULL REFERENCES copies(id) ON DELETE CASCADE,kind INTEGER NOT NULL,scope TEXT NOT NULL,
        local_text TEXT NOT NULL,total TEXT NOT NULL)""")
    db.execSQL("CREATE INDEX plot_step_copy ON plot_step(copy_id,seq)")
    db.execSQL("CREATE INDEX plot_step_scope ON plot_step(copy_id,kind,scope,seq)")
    db.execSQL("CREATE TABLE plot_revision(copy_id TEXT PRIMARY KEY REFERENCES copies(id) ON DELETE CASCADE, revision INTEGER NOT NULL,unsafe_legacy INTEGER NOT NULL DEFAULT 0)")
    fun restoreLocal(scope:String,answer:String):String {
        val prior="FROM plot_step ps JOIN plot_turn pt ON pt.seq=ps.seq WHERE ps.kind=0 AND ps.scope=creative_story_memory.thread_id ORDER BY ps.seq DESC LIMIT 1"
        return """UPDATE creative_story_memory SET
            through=COALESCE((SELECT pt.answer $prior),0),overview=COALESCE((SELECT ps.local_text $prior),''),
            total='',total_key='',failure='' WHERE thread_id IN ($scope) AND through>=$answer;"""
    }
    db.execSQL("""CREATE TRIGGER plot_drop BEFORE DELETE ON plot_turn BEGIN
        DELETE FROM plot_step WHERE copy_id=OLD.copy_id AND seq>=OLD.seq;
        ${restoreLocal("SELECT OLD.scope WHERE OLD.kind=0","OLD.answer")}
        UPDATE plot_revision SET revision=revision+1,unsafe_legacy=1 WHERE copy_id=OLD.copy_id; END""")
    db.execSQL("""CREATE TRIGGER plot_created AFTER INSERT ON plot_turn BEGIN
        INSERT OR IGNORE INTO plot_revision(copy_id,revision) VALUES (NEW.copy_id,0); END""")
    db.execSQL("""CREATE TRIGGER plot_message_drop BEFORE DELETE ON messages BEGIN
        DELETE FROM plot_turn WHERE answer=OLD.id OR question=OLD.id; END""")
    db.execSQL("""CREATE TRIGGER plot_scene_drop BEFORE DELETE ON scene_events WHEN OLD.turn IS NOT NULL BEGIN
        DELETE FROM plot_turn WHERE copy_id=OLD.copy_id AND tick=OLD.tick; END""")
    db.execSQL("""CREATE TRIGGER plot_scene_rewind AFTER UPDATE OF rewound,turn ON scene_events
        WHEN NEW.rewound<>0 OR NEW.turn IS NULL BEGIN
        DELETE FROM plot_turn WHERE copy_id=OLD.copy_id AND tick=OLD.tick; END""")
    db.execSQL("""CREATE TRIGGER plot_message_edit AFTER UPDATE OF body,complete ON messages
        WHEN NEW.body IS NOT OLD.body OR NEW.complete<>OLD.complete BEGIN
        UPDATE plot_revision SET revision=revision+1,unsafe_legacy=1 WHERE copy_id IN (SELECT copy_id FROM plot_turn WHERE answer=NEW.id OR question=NEW.id);
        DELETE FROM plot_step WHERE copy_id IN (SELECT copy_id FROM plot_turn WHERE answer=NEW.id OR question=NEW.id)
          AND seq>=(SELECT MIN(seq) FROM plot_turn WHERE answer=NEW.id OR question=NEW.id);
        ${restoreLocal("SELECT scope FROM plot_turn WHERE question=NEW.id OR answer=NEW.id","(SELECT answer FROM plot_turn WHERE question=NEW.id OR answer=NEW.id)")}
        DELETE FROM plot_turn WHERE NEW.complete=0 AND (answer=NEW.id OR question=NEW.id); END""")
    installScenePlotEditTrigger(db)
    db.execSQL("""CREATE TABLE plot_attempt(copy_id TEXT PRIMARY KEY REFERENCES copies(id) ON DELETE CASCADE,
        head INTEGER NOT NULL,through_seq INTEGER NOT NULL,epoch INTEGER NOT NULL,issue TEXT NOT NULL DEFAULT '')""")
    db.execSQL("""CREATE TRIGGER plot_config AFTER UPDATE OF auto_overview,selected ON copies
        WHEN OLD.auto_overview<>NEW.auto_overview OR OLD.selected<>NEW.selected BEGIN
        UPDATE plot_revision SET revision=revision+1 WHERE copy_id=NEW.id; END""")
    val cols = "plot_turn(copy_id,kind,scope,question,answer,tick,legacy)"
    val main = """SELECT n.seq ord,1 phase,n.copy_id copy_id,0 kind,t.id scope,q.id question,a.id answer,NULL tick,n.legacy legacy FROM novel_material_order n
        JOIN messages a ON a.id=CAST(n.origin_id AS INTEGER) AND a.role='assistant' AND a.complete=1
        JOIN threads t ON t.id=a.thread_id AND t.copy_id=n.copy_id
        JOIN messages q ON q.id=(SELECT MAX(x.id) FROM messages x WHERE x.thread_id=t.id AND x.id<a.id)
        WHERE n.source=0 AND q.role='user' AND q.complete=1"""
    val scene = """SELECT n.seq ord,1 phase,n.copy_id copy_id,1 kind,COALESCE(e.conversation_id,'default:'||e.place) scope,NULL question,NULL answer,e.tick tick,n.legacy legacy
        FROM novel_material_order n JOIN scene_events e ON e.copy_id=n.copy_id AND e.tick=n.event_tick
        WHERE n.source=1 AND n.part=1 AND e.turn IS NOT NULL AND e.rewound=0"""
    val fields="copy_id,kind,scope,question,answer,tick,legacy"
    // Text was already marked complete when optional character-state validation failed in older versions.
    // It never entered the novel adoption ledger. Index only the visible q/a, not that invalid state.
    val extra="""SELECT COALESCE((SELECT n.seq FROM novel_material_order n JOIN messages later
            ON later.id=CAST(n.origin_id AS INTEGER) AND later.role='assistant'
            WHERE n.copy_id=t.copy_id AND n.source=0 AND later.thread_id=t.id AND later.id>a.id ORDER BY n.seq LIMIT 1),
            9223372036854775807) ord,0 phase,t.copy_id copy_id,0 kind,t.id scope,q.id question,a.id answer,NULL tick,1 legacy
        FROM creative_state_turns st JOIN messages a ON a.id=st.reply_id AND a.complete=1 AND a.role='assistant'
        JOIN messages q ON q.id=st.input_id AND q.role='user' AND q.complete=1 AND q.thread_id=a.thread_id
        JOIN threads t ON t.id=a.thread_id WHERE st.problem IS NOT NULL AND trim(a.body)<>''
        AND NOT EXISTS(SELECT 1 FROM novel_material_order n WHERE n.copy_id=t.copy_id AND n.source=0 AND n.origin_id=CAST(a.id AS TEXT))"""
    db.execSQL("INSERT INTO $cols SELECT $fields FROM ($main UNION ALL $scene UNION ALL $extra) ORDER BY ord,phase,answer")
    db.execSQL("""CREATE TRIGGER plot_ledger AFTER INSERT ON novel_material_order WHEN NEW.source IN (0,1) BEGIN
        INSERT INTO $cols SELECT $fields FROM ($main AND n.seq=NEW.seq);
        INSERT INTO $cols SELECT $fields FROM ($scene AND n.seq=NEW.seq); END""")
    db.execSQL("""CREATE TRIGGER plot_visible_text AFTER INSERT ON creative_state_turns WHEN NEW.problem IS NOT NULL BEGIN
        INSERT INTO $cols SELECT t.copy_id,0,t.id,q.id,a.id,NULL,0 FROM messages a JOIN messages q ON q.id=NEW.input_id
        AND q.role='user' AND q.complete=1 AND q.thread_id=a.thread_id JOIN threads t ON t.id=a.thread_id
        WHERE a.id=NEW.reply_id AND a.role='assistant' AND a.complete=1 AND trim(a.body)<>''; END""")
}

// The scene JSON holds dialogue and role state together. Only a verified state-only write
// increments this counter. Ordinary edits and withdrawals still invalidate the shared plot.
internal fun installScenePlotEditTrigger(db: SQLiteDatabase) {
    db.execSQL("ALTER TABLE scene_events ADD COLUMN state_revision INTEGER NOT NULL DEFAULT 0")
    db.execSQL("DROP TRIGGER IF EXISTS plot_scene_edit")
    db.execSQL("""CREATE TRIGGER plot_scene_edit AFTER UPDATE OF turn ON scene_events
        WHEN NEW.turn IS NOT NULL AND NEW.turn IS NOT OLD.turn AND NEW.rewound=0
        AND NEW.state_revision=OLD.state_revision BEGIN
        UPDATE plot_revision SET revision=revision+1,unsafe_legacy=1 WHERE copy_id=NEW.copy_id;
        DELETE FROM plot_step WHERE copy_id=NEW.copy_id AND seq>=(SELECT seq FROM plot_turn WHERE copy_id=NEW.copy_id AND tick=NEW.tick); END""")
}

internal data class OverviewReset(val version:Long=0,val messageFloor:Long=0,val plotFloor:Long=0)
internal fun createOverviewReset(db:SQLiteDatabase) {
    db.execSQL("CREATE TABLE IF NOT EXISTS overview_reset(singleton INTEGER PRIMARY KEY,version INTEGER NOT NULL,message_floor INTEGER NOT NULL,plot_floor INTEGER NOT NULL)")
    db.execSQL("INSERT OR IGNORE INTO overview_reset VALUES(1,0,0,0)")
}
internal fun SQLiteDatabase.overviewReset():OverviewReset =
    queryList("SELECT version,message_floor,plot_floor FROM overview_reset WHERE singleton=1"){OverviewReset(getLong(0),getLong(1),getLong(2))}.single()

internal data class PlotScope(val kind: Int, val id: String)
internal data class PlotScene(val place: String, val name: String, val id: String, val text: String, val pending: Boolean)
internal data class PlotVersion(val head: Long, val through: Long, val epoch: Long, val total: String, val floor:Long=0) {
    val current get() = head == through
}
internal fun SQLiteDatabase.plotVersion(copy: String) = queryList("""SELECT
    MAX((SELECT plot_floor FROM overview_reset WHERE singleton=1),COALESCE((SELECT MAX(seq) FROM plot_turn WHERE copy_id=?),0)),
    MAX((SELECT plot_floor FROM overview_reset WHERE singleton=1),COALESCE((SELECT MAX(seq) FROM plot_step WHERE copy_id=?),0)),
    COALESCE((SELECT revision FROM plot_revision WHERE copy_id=?),0),
    COALESCE((SELECT total FROM plot_step WHERE copy_id=? AND seq>(SELECT plot_floor FROM overview_reset WHERE singleton=1) ORDER BY seq DESC LIMIT 1),''),
    (SELECT plot_floor FROM overview_reset WHERE singleton=1)""", Array(4) { copy }) {
    PlotVersion(getLong(0),getLong(1),getLong(2),normalizePlotSummary(getString(3)),getLong(4))
}.single()

internal data class PlotCoverage(val done:Int=0,val total:Int=0,val issue:PlotIssue?=null)
internal fun SQLiteDatabase.plotCoverage(copy:String):PlotCoverage {
    val v=plotVersion(copy)
    val (done,total)=queryList("SELECT COALESCE(SUM(CASE WHEN seq<=CAST(? AS INTEGER) THEN 1 ELSE 0 END),0),COUNT(*) FROM plot_turn WHERE copy_id=? AND seq>?",
        arrayOf(v.through.toString(),copy,v.floor.toString())){ getInt(0) to getInt(1) }.single()
    val issue=queryList("SELECT issue FROM plot_attempt WHERE copy_id=? AND head=? AND through_seq=? AND epoch=?",
        arrayOf(copy,v.head.toString(),v.through.toString(),v.epoch.toString())){ getString(0) }.singleOrNull()
    return PlotCoverage(done,total,PlotIssue.entries.find{it.name==issue})
}

internal fun SQLiteDatabase.plotScenes(copy: String) = queryList("""SELECT s.place,s.title,s.id,
    COALESCE((SELECT p.local_text FROM plot_step p WHERE p.copy_id=s.copy_id AND p.kind=1 AND p.scope=s.id AND p.seq>(SELECT plot_floor FROM overview_reset WHERE singleton=1) ORDER BY p.seq DESC LIMIT 1),''),
    COALESCE((SELECT MAX(seq) FROM plot_step WHERE copy_id=s.copy_id AND kind=1 AND scope=s.id AND seq>(SELECT plot_floor FROM overview_reset WHERE singleton=1)),0)<
    COALESCE((SELECT MAX(seq) FROM plot_turn WHERE copy_id=s.copy_id AND kind=1 AND scope=s.id AND seq>(SELECT plot_floor FROM overview_reset WHERE singleton=1)),0)
    FROM scene_conversations s WHERE s.copy_id=? ORDER BY s.place,s.created_tick,s.rowid""", arrayOf(copy)) {
    PlotScene(getString(0),getString(1),getString(2),normalizePlotSummary(getString(3)),getInt(4)!=0)
}

internal data class PlotFact(val seq: Long,val scope: PlotScope,val answer: Long,val source: String,val text: String)
internal data class PlotBatch(val version: PlotVersion,val facts: List<PlotFact>,val oldLocal: String)
internal data class PlotPair(val local: String,val full: String)

internal fun SQLiteDatabase.plotBatch(copy: String, version: PlotVersion,throughHead:Long=version.head): PlotBatch? {
    val facts=mutableListOf<PlotFact>()
    rawQuery("""SELECT p.seq,p.kind,p.scope,p.answer,p.legacy,t.title,
        q.id,a.id,
        e.place,s.title,e.turn FROM plot_turn p
        LEFT JOIN threads t ON p.kind=0 AND t.id=p.scope AND t.copy_id=p.copy_id
        LEFT JOIN messages q ON q.id=p.question LEFT JOIN messages a ON a.id=p.answer
        LEFT JOIN scene_events e ON e.copy_id=p.copy_id AND e.tick=p.tick AND e.rewound=0
        LEFT JOIN scene_conversations s ON s.copy_id=p.copy_id AND s.id=p.scope
        WHERE p.copy_id=? AND p.seq>? AND p.seq<=? ORDER BY p.seq LIMIT 6""",arrayOf(copy,version.through.toString(),throughHead.toString())).use { rows ->
        while(rows.moveToNext()) {
            val scope=PlotScope(rows.getInt(1),rows.getString(2))
            if(facts.isNotEmpty() && facts.first().scope!=scope) break
            val source=if(scope.kind==0) "主线章节「"+rows.getString(5)+"」" else "场景「"+rows.getString(8)+"」会话「"+(rows.getString(9)?:"会话 1")+"」"
            val material=try {
                if(scope.kind==0) {
                    val q=if(rows.isNull(6))null else queryList("SELECT body FROM messages WHERE id=? AND thread_id=?",arrayOf(rows.getLong(6).toString(),scope.id)){getString(0)}.singleOrNull()
                    val a=if(rows.isNull(7))null else queryList("SELECT body FROM messages WHERE id=? AND thread_id=?",arrayOf(rows.getLong(7).toString(),scope.id)){getString(0)}.singleOrNull()
                    if(q==null || a.isNullOrBlank()) throw PlotProblem(PlotIssue.SOURCE)
                    "玩家提交："+q+"\n已完成正文："+a
                } else {
                    val obj=JSONObject(rows.getString(10) ?: throw PlotProblem(PlotIssue.SOURCE))
                    val replies=obj.getJSONArray("replies")
                    if(replies.length()==0 && (!obj.optBoolean("withdrawnReplies") || obj.optString("words").isBlank())) throw PlotProblem(PlotIssue.SOURCE)
                    buildString {
                        val words=obj.optString("words")
                        if(words.isNotBlank()) appendLine("玩家："+words)
                        for(i in 0 until replies.length()) replies.getJSONObject(i).let {
                            val body=it.opt("text") as? String
                            if(body.isNullOrBlank()) throw PlotProblem(PlotIssue.SOURCE)
                            appendLine(it.optString("name")+"："+body)
                        }
                    }
                }
            } catch(e:Exception) {
                if(facts.isNotEmpty()) break // Commit a valid prefix first. Never skip an unreadable turn.
                throw PlotProblem(PlotIssue.SOURCE)
            }
            val text=(if(rows.getInt(4)!=0) "旧档，跨线路先后未知。\n" else "")+material
            facts+=PlotFact(rows.getLong(0),scope,rows.getLong(3),source,text)
        }
    }
    val scope=facts.firstOrNull()?.scope ?: return null
    val local=queryList("""SELECT local_text FROM plot_step WHERE copy_id=? AND kind=? AND scope=? AND seq>(SELECT plot_floor FROM overview_reset WHERE singleton=1) ORDER BY seq DESC LIMIT 1""",
        arrayOf(copy,scope.kind.toString(),scope.id)) { getString(0) }.firstOrNull().orEmpty()
    return PlotBatch(version,facts,normalizePlotSummary(local))
}

internal fun SQLiteDatabase.storePlotBatch(copy:String,batch:PlotBatch,pair:PlotPair,automatic:Boolean):Boolean {
    val before=plotVersion(copy)
    if(before.epoch!=batch.version.epoch || before.through!=batch.version.through || batch.facts.isEmpty()) return false
    if(queryList("SELECT auto_overview FROM copies WHERE id=?",arrayOf(copy)){getInt(0)!=0}.singleOrNull()?.let { !automatic || it }!=true) return false
    val end=batch.facts.last()
    insertOrThrow("plot_step",null,values("copy_id" to copy,"seq" to end.seq,"kind" to end.scope.kind,"scope" to end.scope.id,
        "local_text" to pair.local,"total" to pair.full))
    if(end.scope.kind==0) {
        insertWithOnConflict("creative_story_memory",null,values("thread_id" to end.scope.id),SQLiteDatabase.CONFLICT_IGNORE)
        update("creative_story_memory",values("through" to end.answer,"overview" to pair.local,"failure" to ""),
            "thread_id=? AND through<=?",arrayOf(end.scope.id,end.answer.toString()))
    }
    return true
}
