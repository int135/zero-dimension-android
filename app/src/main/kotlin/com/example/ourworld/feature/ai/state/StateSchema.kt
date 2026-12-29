package com.example.ourworld.feature.ai.state

import org.json.JSONArray
import org.json.JSONObject

internal const val OVERVIEW_PATH = "/当前状态"
internal const val SCENE_TARGET = "scene"
internal enum class StateScope { Role, Scene }
internal enum class StateKind(val title: String) {
    Text("文字"), Number("数值"), Flag("真假"), List("文字列表");

    fun accepts(value: Any): Boolean = when (this) {
        Text -> value is String && value.isNotBlank() && value.length <= 1200
        Number -> value is Number && value.toDouble().let { it.isFinite() && it in -1e9..1e9 }
        Flag -> value is Boolean
        List -> value is JSONArray && value.length() <= 24 &&
            (0 until value.length()).all { (value.opt(it) as? String)?.let { s -> s.isNotBlank() && s.length <= 120 } == true }
    }

    fun fromEditor(raw: String): Any? = when (this) {
        Text -> raw.trim()
        Number -> raw.trim().toLongOrNull() ?: raw.trim().toDoubleOrNull()
        Flag -> when (raw.trim().lowercase()) { "true", "是" -> true; "false", "否" -> false; else -> null }
        List -> if (raw.trim() == "[]") JSONArray() else JSONArray(raw.lines().map(String::trim).filter(String::isNotBlank))
    }
}

internal data class StateField(
    val id: String,
    val path: String,
    val scope: StateScope = StateScope.Role,
    val kind: StateKind = StateKind.Text,
    val locked: Boolean = false,
)

internal data class StateSchema(val fields: List<StateField>) {
    fun forScope(scope: StateScope): List<StateField> = if (scope == StateScope.Scene) {
        fields.filter { it.scope == scope }
    } else {
        val custom = fields.filter { it.scope == scope }
        // The legacy overview is retained for manual editing, never an implicit automatic field.
        listOf(StateField("overview", OVERVIEW_PATH, locked = true)) + custom
    }

    fun encode(): String = JSONArray(fields.map { field ->
        JSONObject().put("id", field.id).put("path", field.path).put("scope", field.scope.name)
            .put("kind", field.kind.name).put("locked", field.locked)
    }).toString()

    fun isValid(): Boolean {
        if (fields.size > 24 || fields.map { it.id }.distinct().size != fields.size) return false
        if (fields.any { it.id == "overview" || it.id.isBlank() || statePath(it.path) == null ||
                it.scope == StateScope.Role && (it.path == OVERVIEW_PATH || it.path.startsWith("$OVERVIEW_PATH/")) }) return false
        return fields.groupBy { it.scope }.values.all { scoped ->
            scoped.map { it.path }.distinct().size == scoped.size &&
                scoped.none { first -> scoped.any { second -> second.path.startsWith(first.path + "/") } }
        }
    }

    companion object {
        // 仅用于未定义框架的副本。固定 ID 让重启、改名及按章节回放沿用同一条状态。
        fun characterDefaults() = StateSchema(listOf(
            StateField("built-in:location", "/位置"),
            StateField("built-in:outfit", "/穿着"),
            StateField("built-in:physical", "/身体状况"),
            StateField("built-in:mood", "/情绪"),
            StateField("built-in:action", "/动作"),
        ))

        internal fun legacyCharacterDefaults() = StateSchema(characterDefaults().fields.dropLast(1) + listOf(
            StateField("built-in:action", "/正在做的事"),
            StateField("built-in:meals", "/饮食记录", kind = StateKind.List),
            StateField("built-in:items", "/随身物品", kind = StateKind.List),
        ))

        fun decode(text: String): StateSchema {
            val rows = JSONArray(text)
            val decoded = StateSchema((0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                StateField(row.getString("id"), row.getString("path"), StateScope.valueOf(row.getString("scope")),
                    StateKind.valueOf(row.getString("kind")), row.optBoolean("locked"))
            })
            // A previously saved, unmodified preset should follow the new defaults.
            // User-defined schemas (including deliberately empty ones) stay untouched.
            return if (decoded == legacyCharacterDefaults()) characterDefaults() else decoded
        }
    }

    // Legacy snapshots use display names, whereas chapter deltas already use stable field IDs.
    fun roleSnapshot(raw: String, includeOverview: Boolean = true): JSONObject {
        val source = JSONObject(raw)
        if (!source.has("动作") && fields.any { it.id == "built-in:action" && it.path == "/动作" } &&
            fields.none { it.scope == StateScope.Role && it.path == "/正在做的事" }) {
            source.optString("正在做的事").takeIf { it.isNotBlank() }?.let { source.put("动作", it) }
        }
        return projectState(source, if (includeOverview) forScope(StateScope.Role) else fields.filter { it.scope == StateScope.Role })
    }
}

private val pointerEscape = Regex("~(?:[^01]|$)")
private val reservedPath = setOf("characterId", "version", "__proto__", "prototype", "constructor")

// 路径仅能指向用户声明的树节点。斜杠和波浪号按 JSON Pointer 转义。
internal fun statePath(path: String): List<String>? {
    if (!path.startsWith('/') || path.length > 160 || pointerEscape.containsMatchIn(path)) return null
    val segments = path.drop(1).split('/').map { it.replace("~1", "/").replace("~0", "~") }
    if (segments.size > 8 || segments.any {
            it.isBlank() || it.length > 40 || it in reservedPath || it.any(Char::isISOControl)
        }) return null
    return segments
}

internal fun statePointer(title: String): String = "/" + title.replace("~", "~0").replace("/", "~1")

internal fun JSONObject.stateValue(path: String): Any? = statePath(path)?.let { keys ->
    val parent = keys.dropLast(1).fold<String, JSONObject?>(this) { node, key -> node?.optJSONObject(key) }
    parent?.opt(keys.last())
}

internal fun JSONObject.putStateValue(path: String, value: Any?) {
    val keys = requireNotNull(statePath(path))
    val parent = keys.dropLast(1).fold(this) { node, key ->
        node.optJSONObject(key) ?: JSONObject().also { node.put(key, it) }
    }
    if (value == null) parent.remove(keys.last()) else parent.put(keys.last(), value)
}

internal fun Any.toEditorText(): String =
    if (this is JSONArray) (0 until length()).joinToString("\n") { optString(it) } else toString()
