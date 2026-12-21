package com.example.ourworld.feature.ai.state

import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import org.json.JSONArray

internal const val STATE_OPEN = "<state_changes>"
internal const val STATE_CLOSE = "</state_changes>"
private const val STATE_LINE_OPEN = "\n$STATE_OPEN"
private const val MISSING_CHANGES = "模型没有返回状态变更数组"
private const val INVALID_CHANGES = "状态变更数组格式无效"
private val jsonFence = Regex("""^```(?:json)?[ \t]*\r?\n""", RegexOption.IGNORE_CASE)
private val fencePrefix = Regex("""^```(?:json)?[ \t]*\r?$""", RegexOption.IGNORE_CASE)

internal data class FinishedStateResponse(
    val replyRemainder: String,
    val changes: List<StateChange>?,
    val problem: String? = null,
) {
    val missingChanges get() = problem == MISSING_CHANGES
}

// JSON 对象与旧式文本加状态块共用一次流。任何状态数据都只由完整包产生。
internal class StateResponseParser(private val online: Boolean = false) {
    private var head: String? = ""
    private var tail = ""
    private val payload = StringBuilder()
    private val preview = JsonReplyPreview()
    private var started = false
    private var trailingObject = false
    private var overflow = false
    private var envelope = false
    private var fenced = false

    fun accept(chunk: String): String {
        val initial = head
        val incoming = if (initial == null) chunk else {
            val text = (initial + chunk).trimStart()
            val fence = jsonFence.find(text)
            val content = if (fence == null) text else text.substring(fence.range.last + 1).trimStart()
            if (content.isEmpty() || content == "[" || text.length < 32 && (
                    "```json".startsWith(text, ignoreCase = true) || fencePrefix.matches(text)
                )) {
                head = text
                return ""
            }
            envelope = content.startsWith('{') || content.startsWith('[') &&
                content.drop(1).trimStart().firstOrNull() in listOf('{', ']')
            fenced = envelope && fence != null
            head = null
            if (envelope) content else text
        }
        if (envelope) {
            // 在线已按 HTTP 响应大小和数据库行容量保护，不能再按 JSON 包字符数截断正文。
            buffer(incoming, if (online) Int.MAX_VALUE else 48_000)
            return if (overflow) "" else preview.accept(incoming)
        }
        if (started) {
            buffer(incoming, if (trailingObject) 1_048_576 else 16_000)
            return ""
        }
        val text = tail + incoming
        // 有的服务先给散文，再另起一行输出 JSON。跨流式分片暂存该行，避免状态数据进入正文。
        val jsonStart = text.indexOf("\n{")
        val start = text.indexOf(STATE_OPEN, ignoreCase = true)
        if (jsonStart >= 0 && (start < 0 || jsonStart < start)) {
            started = true
            trailingObject = true
            tail = ""
            buffer(text.substring(jsonStart), 1_048_576)
            return text.substring(0, jsonStart)
        }
        if (start >= 0) {
            started = true
            tail = ""
            buffer(text.substring(start + STATE_OPEN.length))
            return text.substring(0, start).trimEnd('\r', '\n')
        }
        val held = (minOf(STATE_LINE_OPEN.lastIndex, text.length) downTo 1).firstOrNull {
            text.endsWith(STATE_OPEN.take(it), ignoreCase = true) || text.endsWith(STATE_LINE_OPEN.take(it), ignoreCase = true)
        } ?: 0
        tail = text.takeLast(held)
        return text.dropLast(held)
    }

    fun finish(): FinishedStateResponse {
        if (head != null) return FinishedStateResponse("", null, "模型没有返回正文或状态数据")
        if (overflow) return FinishedStateResponse("", null, "结构化回复超过本机长度限制")
        if (envelope) return finishEnvelope()
        val remainder = tail.takeUnless { it.length >= 6 }.orEmpty()
        if (!started) return FinishedStateResponse(remainder, null, MISSING_CHANGES)
        val text = payload.toString().trim()
        if (trailingObject) {
            val changes = runCatching {
                JsonReader(StringReader(text)).use { reader ->
                    reader.beginObject()
                    require(reader.nextName() in setOf("stateChanges", "state_changes"))
                    val result = reader.readChanges()
                    reader.endObject()
                    require(reader.peek() == JsonToken.END_DOCUMENT)
                    result
                }
            }.getOrNull()
            if (changes != null) return FinishedStateResponse("", changes)
            if (Regex("""^\{\s*"state(?:Changes|_changes)"\s*:""").containsMatchIn(text))
                return FinishedStateResponse("", null, INVALID_CHANGES)
            return FinishedStateResponse(payload.toString(), null, MISSING_CHANGES)
        }
        if (!text.endsWith(STATE_CLOSE, ignoreCase = true)) {
            return FinishedStateResponse(remainder, null, "状态变更块没有闭合")
        }
        val changes = parseStateChanges(text.dropLast(STATE_CLOSE.length).trim())
        return FinishedStateResponse(remainder, changes, INVALID_CHANGES.takeIf { changes == null })
    }

    private fun finishEnvelope(): FinishedStateResponse {
        val text = payload.toString().trim().let { if (fenced) it.removeSuffix("```").trimEnd() else it }
        var reply = ""
        var foundChanges = false
        val valid = runCatching {
            JsonReader(StringReader(text)).use { reader ->
                reader.isLenient = false
                reader.beginObject()
                val keys = mutableSetOf<String>()
                while (reader.hasNext()) {
                    val key = reader.nextName().let { if (it == "state_changes") "stateChanges" else it }
                    require(keys.add(key))
                    when (key) {
                        "reply" -> reply = reader.readString()
                        "stateChanges" -> { foundChanges = true; reader.skipValue() }
                        else -> error("未知的回复字段")
                    }
                }
                reader.endObject()
                require(reader.peek() == JsonToken.END_DOCUMENT)
            }
        }.isSuccess
        val remainder = preview.remaining(reply)
        if (!valid) return FinishedStateResponse(remainder.orEmpty(), null, "结构化回复不是完整的 JSON 对象")
        if (reply.isBlank()) return FinishedStateResponse("", null, "结构化回复缺少正文")
        if (remainder == null) return FinishedStateResponse("", null, "结构化正文与流式内容不一致")
        if (!foundChanges) return FinishedStateResponse(remainder, null, MISSING_CHANGES)

        // 先校验并提取完整正文，再校验数组。数组无效时也能把正文标为未确认。
        val changes = runCatching {
            JsonReader(StringReader(text)).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    if (reader.nextName() in setOf("stateChanges", "state_changes")) return@use reader.readChanges()
                    reader.skipValue()
                }
                null
            }
        }.getOrNull()
        return FinishedStateResponse(remainder, changes, INVALID_CHANGES.takeIf { changes == null })
    }

    private fun buffer(text: String, limit: Int = 16_000) {
        if (overflow) return
        if (text.length + payload.length > limit) {
            payload.clear()
            overflow = true
        } else payload.append(text)
    }
}

internal fun parseStateChanges(raw: String): List<StateChange>? = runCatching {
    JsonReader(StringReader(raw)).use { reader ->
        reader.isLenient = false
        reader.readChanges().also { require(reader.peek() == JsonToken.END_DOCUMENT) }
    }
}.getOrNull()

internal data class RecoveredStateResponse(val changes: List<StateChange>? = null, val problem: String? = null)

// 从已识别的包装中提取一份完整指令。允许正文和元数据，拒绝重复数组或不完整的响应。
internal fun parseRecoveredState(raw: String, evidenceById: Map<Int, String>): RecoveredStateResponse {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return RecoveredStateResponse(problem = "补取返回空白")
    val text = when {
        jsonFence.containsMatchIn(trimmed) -> {
            if (!trimmed.endsWith("```")) return RecoveredStateResponse(problem = "补取的 JSON 代码块未结束")
            trimmed.replaceFirst(jsonFence, "").dropLast(3).trim()
        }
        trimmed.startsWith(STATE_OPEN, ignoreCase = true) -> {
            if (!trimmed.endsWith(STATE_CLOSE, ignoreCase = true)) {
                return RecoveredStateResponse(problem = "补取的状态块未结束")
            }
            trimmed.drop(STATE_OPEN.length).dropLast(STATE_CLOSE.length).trim()
        }
        else -> trimmed
    }
    if (!text.startsWith('{') && !text.startsWith('[')) {
        return RecoveredStateResponse(problem = "补取没有返回 JSON 状态数据")
    }
    var arrayWasPresent = text.startsWith('[')
    val changes = runCatching {
        JsonReader(StringReader(text)).use { reader ->
            reader.isLenient = false
            val batch = if (arrayWasPresent) reader.readChanges(evidenceById) else {
                reader.beginObject()
                var found: List<StateChange>? = null
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "stateChanges", "state_changes" -> {
                            if (arrayWasPresent) return RecoveredStateResponse(problem = "补取包含多份状态变更数组")
                            arrayWasPresent = true
                            found = reader.readChanges(evidenceById)
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
                found
            }
            require(reader.peek() == JsonToken.END_DOCUMENT)
            batch
        }
    }
    return when {
        changes.isFailure -> RecoveredStateResponse(problem = if (arrayWasPresent) "补取的状态变更数组不完整或格式无效" else "补取返回的 JSON 不完整")
        changes.getOrNull() == null -> RecoveredStateResponse(problem = "补取的 JSON 缺少状态变更数组")
        else -> RecoveredStateResponse(changes = changes.getOrThrow())
    }
}

private fun JsonReader.readChanges(evidenceById: Map<Int, String>? = null): List<StateChange> {
    beginArray()
    var count = 0
    val entries = buildList {
        while (hasNext()) {
            require(++count <= 32)
            beginObject()
            val keys = mutableSetOf<String>()
            var target: String? = null
            var op = ""
            var path = ""
            var evidence = ""
            var evidenceId: Int? = null
            var value: Any? = null
            while (hasNext()) {
                val rawKey = nextName()
                val key = if (evidenceById != null && rawKey == "evidence_id") "evidenceId" else rawKey
                require(keys.add(key))
                when (key) {
                    "target" -> target = readString()
                    "op" -> op = readString()
                    "path" -> path = readString()
                    "evidence" -> if (evidenceById != null && peek() == JsonToken.NUMBER) {
                        require(keys.add("evidenceId"))
                        evidenceId = nextString().toIntOrNull()
                    } else evidence = readString()
                    "evidenceId" -> {
                        require(evidenceById != null && peek() in setOf(JsonToken.NUMBER, JsonToken.STRING))
                        evidenceId = nextString().toIntOrNull()
                    }
                    "value" -> if (evidenceById != null && peek() == JsonToken.NULL) nextNull() else value = readValue()
                    else -> error("未知的状态协议字段")
                }
            }
            endObject()
            val indexed = "evidenceId" in keys
            // 完整读取单项后区分字段缺失和 JSON 结构损坏。后者仍然拒绝整包。
            if (op == "append" && path == "/饮食记录") op = "add"
            val valid = op in setOf("set", "add", "replace", "remove") && statePath(path) != null &&
                (indexed || evidence.isNotBlank()) &&
                if (op == "remove") value == null && (evidenceById != null || "value" !in keys) else value != null
            if (!valid) {
                require(evidenceById == null)
                continue
            }
            // 索引只解析为应用本轮发出的原文。不存在的索引交给引擎判为缺少依据。
            val cited = if (indexed) evidenceId?.let { evidenceById?.get(it) }.orEmpty() else evidence
            add(StateChange(target, op, path, value, cited))
        }
    }
    endArray()
    require(count == 0 || entries.isNotEmpty())
    return entries
}

private fun JsonReader.readString(): String {
    require(peek() == JsonToken.STRING)
    return nextString()
}

private fun JsonReader.readValue(): Any = when (peek()) {
    JsonToken.STRING -> nextString()
    JsonToken.NUMBER -> nextString().let { it.toLongOrNull() ?: it.toDouble().also { n -> require(n.isFinite()) } }
    JsonToken.BOOLEAN -> nextBoolean()
    JsonToken.BEGIN_ARRAY -> {
        beginArray()
        val list = buildList {
            while (hasNext()) {
                require(size < 24)
                add(readString())
            }
        }
        endArray()
        JSONArray(list)
    }
    else -> error("未知的状态值类型")
}
