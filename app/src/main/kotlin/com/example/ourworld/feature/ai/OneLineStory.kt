package com.example.ourworld.feature.ai

import kotlinx.coroutines.currentCoroutineContext
import com.example.ourworld.feature.ai.state.PROSE_STATE_RULE
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal const val STORY_DEFAULT = 10_000
internal const val STORY_SEED_LIMIT = 300
private val storyRange = 1_000..30_000
private val endings = Regex("""[。！？!?…]+[”’」』）】"]*""")

internal fun storyTarget(raw: String): Int? =
    raw.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.takeIf { it in storyRange }

private inline fun walkHan(text: String, visit: (Int) -> Unit) {
    var offset = 0
    while (offset < text.length) {
        val point = text.codePointAt(offset)
        if (Character.UnicodeScript.of(point) == Character.UnicodeScript.HAN) visit(offset)
        offset += Character.charCount(point)
    }
}

internal fun hanCount(text: String): Int {
    var count = 0
    walkHan(text) { count++ }
    return count
}

private fun hanEnd(text: String, limit: Int): Int {
    var count = 0
    walkHan(text) { if (++count > limit) return it }
    return text.length
}

internal fun encodeStory(draft: StoryDraft): String = JSONObject()
    .put("seed", draft.seed).put("target", draft.target).put("outline", draft.outline)
    .apply { draft.source?.let { put("source", it.json()) } }
    .put("statePacket", draft.statePacket)
    .put("parts", JSONArray(draft.parts)).put("finished", draft.finished).toString()

internal fun decodeStory(payload: String): StoryDraft {
    val json = JSONObject(payload)
    val parts = json.getJSONArray("parts")
    return StoryDraft(json.getString("seed"), json.getInt("target"), json.getString("outline"),
        List(parts.length()) { parts.getString(it) }, json.getBoolean("finished"), json.optJSONObject("source")?.let(StorySource::decode),
        json.opt("statePacket") as? String)
}

/** Immutable same-copy excerpts, pinned when the author starts; never a generated plan. */
internal data class StorySource(val copyId: String, val thread: String?, val chapter: Long?,
    val revision: Long, val tailId: Long, val facts: String, val contactRevision: Long = 0, val overviewVersion:Long=0,val overviewEnabled:Boolean=true,
    val playerRole: PlayerRoleCard = PlayerRoleCard(), val memoryKey: String? = null,
    val reference: PlotReference = PlotReference()) {
    init { require(copyId.isNotBlank() && (facts.isNotBlank() || !reference.empty)) }
    val usesContactEvidence get() = "\n同副本私信摘录（" in facts || facts.startsWith("同副本私信摘录（")
    fun json() = JSONObject().put("copy", copyId).put("thread", thread ?: JSONObject.NULL)
        .put("chapter", chapter ?: JSONObject.NULL).put("revision", revision).put("tailId", tailId).put("facts", facts).put("contactRevision", contactRevision).put("overviewVersion",overviewVersion).put("overviewEnabled",overviewEnabled)
        .apply { if (!playerRole.isEmpty) put("playerRole", playerRole.encode()) }
        .put("memoryKey", memoryKey)
        .apply { if (!reference.empty) put("reference", reference.json().put("label", reference.label)) }
    companion object {
        fun decode(j: JSONObject) = StorySource(j.getString("copy"),
            if (j.isNull("thread")) null else j.getString("thread"), if (j.isNull("chapter")) null else j.getLong("chapter"),
            j.getLong("revision"), j.getLong("tailId"), j.getString("facts"), j.optLong("contactRevision", 0L),j.optLong("overviewVersion",0L),j.optBoolean("overviewEnabled",true),
            PlayerRoleCard.decode(j.optString("playerRole")), j.opt("memoryKey") as? String,
            j.optJSONObject("reference")?.let {
                PlotReference(it.optString("label"),it.optString("full"),it.optString("early"),session=it.optString("session"))
            } ?: PlotReference())
    }
}

internal data class StoryDraft(
    val seed: String,
    val target: Int,
    val outline: String = "",
    val parts: List<String> = emptyList(),
    val finished: Boolean = false,
    val source: StorySource? = null, // null only for old outline-first jobs, kept for local preview
    val statePacket: String? = null, // Only the last completed segment may be adopted.
) {
    val body = parts.joinToString("\n\n")
    val count = hanCount(body)
    init {
        require(target in storyRange)
        require(outline.length <= 480 && (source == null || outline.isEmpty()))
        require(body.length <= 220_000 && count <= target && (!finished || count >= target - tolerance(target)))
    }
}

private fun tolerance(target: Int) = (target / 100).coerceAtMost(100)
internal data class StoryPrompt(val instruction: String, val prompt: String, val tokenBudget: Int)
internal data class StorySegmentState(val packet: String, val snapshot: String)
internal class StoryIssue(message: String) : Exception(message)

private fun String.tail(limit: Int): String {
    val start = (length - limit).coerceAtLeast(0)
    return substring(if (getOrNull(start)?.isLowSurrogate() == true) start + 1 else start)
}

/** Normalize generated prose only, never the user's synopsis. Stop at a sentence, not in a word. */
private fun usableProse(raw: String, draft: StoryDraft, request: Int, final: Boolean): String? {
    val text = raw.trim().removePrefix("正文：").trim()
    if (text.isEmpty() || text.startsWith("提纲") || text.startsWith("大纲") ||
        text.startsWith("```") || text.startsWith("{") || text.contains("<think>")) return null
    val room = draft.target - draft.count
    val budget = minOf(room, request + request / 3)
    val over = hanEnd(text, budget)
    val end = endings.findAll(text.take(over)).lastOrNull()?.range?.last ?: return null
    val part = text.substring(0, end + 1)
    val size = hanCount(part)
    if (size < minOf(120, request / 2) || part.length > 5 * size || draft.body.contains(part)) return null
    if (draft.count > 0 && draft.body.contains(part.take(75))) return null
    if (part.length >= 75 && draft.source?.facts?.contains(part.take(75)) == true) return null
    if (part.length >= 120 && part.indexOf(part.take(60), startIndex = 60) >= 0) return null
    if (final && room - size <= tolerance(draft.target) && hanCount(text) > room + tolerance(draft.target)) {
        // An overlong reply may overshoot the requested stopping point; retry the segment.
        return null
    }
    return part
}

/** Single route; all continuation segments have bounded context, never the whole manuscript. */
internal class OneLineWriter(
    online: Boolean,
    private val prepare: suspend (StoryDraft, Int) -> StorySegmentState? = { _, _ -> null },
    private val generate: suspend (StoryPrompt) -> String,
) {
    private val step = if (online) 1100 else 600

    suspend fun write(start: StoryDraft, checkpoint: suspend (StoryDraft) -> Unit): StoryDraft {
        var current = start
        val source = current.source ?: throw StoryIssue("旧版从提纲开始的进度只能预览，不能混入当前续写。")
        if (current.finished) return current
        // A model repeatedly returning stubs cannot spin forever or run up an unbounded API bill.
        val limit = 4 * ((current.target + step - 1) / step) + 4
        while (!current.finished) {
            currentCoroutineContext().ensureActive()
            if (current.parts.size - start.parts.size >= limit) {
                throw StoryIssue("模型连续返回短段，已暂停。可检查预览后继续。")
            }
            val left = current.target - current.count
            val final = left <= step + step / 4
            val wanted = if (final) left else minOf(step, left / 2)
            val state = if (source.memoryKey == null) null else {
                prepare(current, wanted) ?: throw StoryIssue("本段尚未写入角色状态，已暂停续写。")
            }
            val turn = StoryPrompt(
                "承接原作末尾，按作者指定走向续写正文，保留角色、关系及既有事实，不复述前文或强行完结。\n默认以用户“我”的第一人称叙述，其他角色用姓名指代，不擅自给玩家起名。对白用中文双引号括起，独立成段，与旁白分开。\n视角和排版遵从作者明确要求。"
                    .withPlayerRole(source.playerRole) + (if (state == null) "" else "\n$PROSE_STATE_RULE") +
                    (if (source.reference.empty) "" else "\n$OVERVIEW_GUIDE"),
                buildString {
                    if (!source.reference.empty) appendLine(source.reference.sections())
                    appendLine(source.facts)
                    if (current.seed.isNotBlank()) appendLine("作者给接下来的方向：${current.seed}")
                    if (current.body.isNotEmpty()) appendLine("本次续写最新末尾（从这里接）：${current.body}")
                    if (state != null) appendLine(state.snapshot)
                    appendLine("本次新增已写 ${current.count} / ${current.target} 汉字。本次只写约 $wanted 个汉字，标点不计。")
                    append(if (final) "到达本次篇幅后自然停在完整句末，不必收束全章或全书。"
                        else "只写随后发生的正文，在完整句末停笔。")
                },
                (wanted * 2 + 340).coerceIn(512, 3200),
            )
            val part = request(turn) { usableProse(it, current, wanted, final) }
            val done = final && left - hanCount(part) <= tolerance(current.target)
            current = current.copy(parts = current.parts + part, finished = done, statePacket = state?.packet)
            checkpoint(current)
        }
        return current
    }

    private suspend fun request(prompt: StoryPrompt, accept: (String) -> String?): String {
        repeat(2) { attempt ->
            currentCoroutineContext().ensureActive()
            val input = if (attempt == 0) prompt else prompt.copy(
                prompt = prompt.prompt + "\n上次格式、长度或内容不合适。请从同一承接点重试，保持原有设定，不要重复，控制篇幅，写到完整句末。"
            )
            val answer = generate(input)
            currentCoroutineContext().ensureActive()
            accept(answer)?.let { return it }
        }
        throw StoryIssue("连续两次未得到合适内容，已暂停。可重新尝试，已写正文不会丢失。")
    }
}
