package com.example.ourworld.feature.ai

import org.json.JSONArray
import org.json.JSONObject

internal const val CHARACTER_MEMORY_LIMIT = 420
internal const val MEMORY_FIELD_TITLE_LIMIT = 24
internal const val MAX_MEMORY_PAYLOAD = 12_000

internal data class CharacterMemoryField(val id: String, val title: String)

// 旧版预置 ID 与名称只在升级时使用。改过名称的要素仍由用户管理。
internal val legacyCharacterMemoryFrame = listOf(
    CharacterMemoryField("date", "剧情日期"),
    CharacterMemoryField("personality", "性格"),
    CharacterMemoryField("hobbies", "爱好"),
    CharacterMemoryField("physical", "身体状态"),
    CharacterMemoryField("demeanor", "神态"),
    CharacterMemoryField("outfit", "穿搭"),
    CharacterMemoryField("relationships", "关系与好感"),
    CharacterMemoryField("actions", "已做事项"),
)

internal fun decodeMemoryFrame(value: String?, default: List<CharacterMemoryField> = emptyList()): List<CharacterMemoryField> {
    if (value == null) return default
    return runCatching {
        val rows = JSONArray(value)
        buildList {
            for (index in 0 until rows.length()) {
                val row = rows.getJSONObject(index)
                add(CharacterMemoryField(row.getString("id"), row.getString("title")))
            }
        }
    }.getOrDefault(default)
}

internal fun encodeMemoryFrame(frame: List<CharacterMemoryField>): String =
    JSONArray(frame.map { JSONObject().put("id", it.id).put("title", it.title) }).toString()

internal data class CreativeCharacterMemory(
    val fields: Map<String, String> = emptyMap(),
    val fieldsAfterSummary: Set<String> = emptySet(),
    val states: List<CreativeStateEntry> = emptyList(),
    val nextStateId: Int = 1,
    val snapshot: String? = null,
    val manuallyEdited: Boolean = false,
) {
    operator fun get(id: String) = fields[id].orEmpty()
    val summary: String
        get() {
            val confirmed = states.filter { it.value.isNotBlank() || it.cleared }
            if (confirmed.isEmpty()) return snapshot.orEmpty()
            val lines = confirmed.map { if (it.cleared) "${it.title}已清除。" else it.line }
            if (snapshot.isNullOrBlank()) return lines.joinToString("\n")
            val slots = confirmed.mapNotNull { it.slot }.toSet()
            val previous = snapshot.lineSequence().filterNot { line ->
                summaryEntries(line).singleOrNull()?.slot?.let(slots::contains) == true
            }.joinToString("\n").trim()
            return (lines + previous).filter(String::isNotBlank).joinToString("\n")
        }
    private val clothingState get() = states.firstOrNull { it.section == CharacterSummarySection.Clothing &&
        (it.value.isNotBlank() || it.cleared) }
    val currentClothing get() = if (clothingState != null) clothingState?.value?.takeIf(String::isNotBlank)?.trimEnd('。', '.')
    else summaryEntries(snapshot.orEmpty()).firstOrNull { it.section == CharacterSummarySection.Clothing }?.value?.trimEnd('。', '.')
    val hasClothingState get() = clothingState != null || currentClothing != null

    // 模型确认的是一份完整现状，更新时整体替换，旧值不会继续混进下一轮。
    fun withSnapshot(text: String, manual: Boolean = false): CreativeCharacterMemory {
        val clean = text.trim()
        if (snapshot == clean && states.isEmpty() && fieldsAfterSummary.isEmpty()) return this
        return copy(snapshot = clean, manuallyEdited = manual && clean.isNotBlank(), states = emptyList(), nextStateId = 1,
            fieldsAfterSummary = emptySet())
    }

    fun with(id: String, value: String): CreativeCharacterMemory {
        val trimmed = value.trim()
        if (this[id] == trimmed) return this
        return copy(
            fields = if (trimmed.isEmpty()) fields - id else fields + (id to trimmed),
            fieldsAfterSummary = if ((snapshot != null || states.isNotEmpty()) && trimmed.isNotEmpty()) fieldsAfterSummary + id else fieldsAfterSummary - id,
        )
    }

    fun withState(entry: CreativeStateEntry): CreativeCharacterMemory {
        val previous = states.firstOrNull { it.id == entry.id }
        if (previous == entry) return this
        return if (previous == null) copy(states = listOf(entry) + states, nextStateId = maxOf(nextStateId, entry.id + 1))
        else copy(states = states.map { if (it.id == entry.id) entry else it })
    }

    fun withStateValue(proposed: CreativeStateEntry): CreativeCharacterMemory {
        val existing = states.singleOrNull { it.matchesSlot(proposed) }
        return withState(if (existing == null) proposed.copy(id = nextStateId)
        else if (existing.value == proposed.value && !existing.cleared) existing
        else existing.copy(value = proposed.value, manual = false, cleared = false))
    }

    fun withCurrentStates(updates: Map<String, String>) = updates.entries.fold(this) { memory, (title, value) ->
        memory.withStateValue(stateEntry(memory.nextStateId, title, value))
    }

    fun keeping(ids: Set<String>) = copy(fields = fields.filterKeys { it in ids }, fieldsAfterSummary = fieldsAfterSummary.intersect(ids))

    fun encode(): String = JSONObject().apply {
        fields.toSortedMap().forEach { (id, value) -> put(id, value) }
        if (fieldsAfterSummary.isNotEmpty()) put(RECENT_FIELDS_KEY, JSONArray(fieldsAfterSummary.sorted()))
        if (snapshot != null) put(SNAPSHOT_KEY, snapshot)
        if (manuallyEdited) put(MANUAL_SNAPSHOT_KEY, true)
        if (states.isNotEmpty() || nextStateId > 1) {
            put(STATES_KEY, JSONArray(states.map { state ->
                JSONObject().put("id", state.id).put("title", state.title).put("value", state.value)
                    .put("section", state.section.name).put("manual", state.manual).put("topic", state.topic)
                    .put("cleared", state.cleared)
            }))
            put(NEXT_STATE_KEY, nextStateId)
        }
    }.toString()

    // 旧版逐项保存过的值并入第一次整段整理。此后只带入整段现状和后续已确认的本机规则。
    fun overview(frame: List<CharacterMemoryField>): String {
        val current = summary
        val legacy = frame.filter { field ->
            this[field.id].isNotBlank() && (field.id in fieldsAfterSummary ||
                snapshot == null && (field.title !in clothingLabels || !hasClothingState))
        }
        if (legacy.isEmpty()) return current
        val labels = legacy.mapTo(mutableSetOf()) { it.title }
        val body = current.lineSequence().filterNot { it.substringBefore('：').substringBefore(':').trim() in labels }
            .joinToString("\n").trim()
        return (legacy.map { it.title + "：" + this[it.id] } + body).filter(String::isNotBlank).joinToString("\n")
    }

    fun context(frame: List<CharacterMemoryField>, budget: Int): String {
        val heading = "当前状态：\n"
        val excerpt = memoryEvidence(overview(frame), budget - estimateCreativeTokens(heading) + 6)
        return if (excerpt.isEmpty()) "" else heading + excerpt
    }

    companion object {
        private const val SUMMARY_KEY = "_state_summary"
        private const val SNAPSHOT_KEY = "_current_snapshot"
        private const val MANUAL_SNAPSHOT_KEY = "_manual_snapshot"
        private const val STATES_KEY = "_current_states"
        private const val NEXT_STATE_KEY = "_next_state_id"
        private const val RECENT_FIELDS_KEY = "_fields_after_summary"
        private const val MANUAL_SUMMARY_KEY = "_manual_state_keys"

        fun decode(value: String): CreativeCharacterMemory = runCatching {
            val source = JSONObject(value)
            val reserved = setOf(SUMMARY_KEY, SNAPSHOT_KEY, MANUAL_SNAPSHOT_KEY, STATES_KEY, NEXT_STATE_KEY,
                RECENT_FIELDS_KEY, MANUAL_SUMMARY_KEY)
            val fields = source.keys().asSequence().filterNot { it in reserved }.mapNotNull { id ->
                source.memoryValue(id)?.let { id to it }
            }.toMap()
            val recent = source.optJSONArray(RECENT_FIELDS_KEY)?.let { array ->
                (0 until array.length()).mapNotNull { (array.opt(it) as? String)?.takeIf(fields::containsKey) }.toSet()
            }.orEmpty()
            // 按旧概述的当前顺序分配初始编号，首次保存后即固定。旧资料留在原有角色和副本内。
            val stored = source.optJSONArray(STATES_KEY)
            val states = if (stored == null) {
                val manual = source.optJSONArray(MANUAL_SUMMARY_KEY)
                val facts = summaryEntries(source.optString(SUMMARY_KEY)).distinctBy { it.slot ?: it.key }
                facts.mapIndexed { index, fact ->
                    val title = when {
                        fact.section == CharacterSummarySection.Clothing -> "衣物"
                        fact.label != null -> fact.text.substringBefore('：').substringBefore(':').trim()
                        else -> ""
                    }
                    CreativeStateEntry(index + 1, title, fact.value, fact.section,
                        manual != null && (0 until manual.length()).any { manual.optString(it) == fact.manualKey })
                }
            } else (0 until stored.length()).mapNotNull { index ->
                val row = stored.optJSONObject(index) ?: return@mapNotNull null
                val id = row.optInt("id")
                if (id <= 0) return@mapNotNull null
                val section = CharacterSummarySection.entries.firstOrNull { it.name == row.optString("section") }
                    ?: CharacterSummarySection.State
                val title = row.optString("title")
                CreativeStateEntry(id, title, row.optString("value"), section, row.optBoolean("manual"),
                    row.optString("topic", title), row.optBoolean("cleared"))
            }.distinctBy { it.id }
            CreativeCharacterMemory(fields, recent, states,
                maxOf(source.optInt(NEXT_STATE_KEY), (states.maxOfOrNull { it.id } ?: 0) + 1),
                source.opt(SNAPSHOT_KEY) as? String, source.optBoolean(MANUAL_SNAPSHOT_KEY))
        }.getOrDefault(CreativeCharacterMemory())
    }
}

internal data class CharacterMemoryChange(
    val characterId: String,
    val before: CreativeCharacterMemory,
    val after: CreativeCharacterMemory,
)

private fun JSONObject.memoryValue(key: String): String? =
    (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= CHARACTER_MEMORY_LIMIT }

internal fun stripMemoryFence(text: String): String =
    if (text.startsWith("```") && '\n' in text) {
        text.substringAfter('\n').removeSuffix("```").trim()
    } else {
        text
    }
