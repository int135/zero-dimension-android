package com.example.ourworld.feature.ai

import android.database.sqlite.SQLiteDatabase
import com.example.ourworld.core.data.ApiError
import org.json.JSONObject

internal const val PLAYER_NAME_RULE = "玩家本轮明确更正姓名时以本轮为准；否则以玩家填写的姓名为准。未填写姓名时，仅使用玩家曾明确自称或确认的姓名，不把 AI 自行生成的旧名字或玩家提到的他人姓名当成主角姓名。没有用户确认的姓名时，不得擅自起名，用“你”等自然称呼；仅在角色理应知晓时称呼该姓名。"

/** A player-authored background, not an NPC, actor, state owner or generated memory. */
data class PlayerRoleCard(
    val identity: String = "",
    val personality: String = "",
    val background: String = "",
    val relationships: String = "",
    val customPrompt: String = "",
    val name: String = "",
) {
    private fun fields() = listOf(
        "姓名" to name, "身份" to identity, "性格" to personality, "背景" to background,
        "人物关系" to relationships, "自定义提示词" to customPrompt,
    )
    internal val isEmpty: Boolean get() = fields().all { it.second.isBlank() }

    internal fun prompt(): String = promptSections().legacy

    internal fun promptSections(): CreativePromptSections = cardSections(includeNameRule = true)

    private fun cardSections(includeNameRule: Boolean): CreativePromptSections {
        val nameRule = if (includeNameRule) PLAYER_NAME_RULE else ""
        if (isEmpty) return CreativePromptSections(legacy = nameRule, rules = nameRule)
        val heading = "【我的角色（玩家主角）】"
        val rules = "以下设定仅供理解玩家所扮演的主角，不代表在场角色必然知晓其中的私人信息或经历。玩家本轮实际输入优先于设定、旧剧情和自定义提示词；不得代替玩家说话、决定或行动，不得改写、转述为其他角色的台词或擅自补全玩家原话。玩家不属于候选发言角色。"
        val fields = buildString {
            for ((label, value) in fields()) if (value.isNotBlank()) {
                appendLine(label + "：")
                appendLine(value)
            }
        }.trimEnd()
        val allRules = listOf(rules, nameRule).filter(String::isNotBlank).joinToString("\n")
        return CreativePromptSections("$heading\n$allRules\n$fields",
            allRules.replace("以下设定", "$heading 中的设定"), "$heading\n$fields")
    }
    internal fun validated(): PlayerRoleCard {
        // Fixed character cap prevents an enormous UI field; the existing request token
        // budget still applies to the whole context rather than silently clipping the card.
        // The universal name guard is system overhead, not player-authored card content.
        if (estimateCreativeTokens(cardSections(includeNameRule = false).legacy) > 1200 || fields().any { it.second.length > 3600 })
            throw ApiError(422, "主角设定过长，请精简后保存")
        return this
    }
    internal fun encode(): String = if (isEmpty) "" else JSONObject()
        .put("identity", identity).put("personality", personality).put("background", background)
        .put("relationships", relationships).put("customPrompt", customPrompt).put("name", name).toString()

    internal companion object {
        fun decode(value: String): PlayerRoleCard {
            if (value.isBlank()) return PlayerRoleCard()
            val data = JSONObject(value)
            return PlayerRoleCard(data.optString("identity"), data.optString("personality"),
                data.optString("background"), data.optString("relationships"), data.optString("customPrompt"),
                data.optString("name"))
        }
    }
}

// Explicit legacy in-memory fixtures can open older schema revisions for migration tests.
internal fun SQLiteDatabase.playerRoleFor(copy: String): PlayerRoleCard =
    if (version < 28) PlayerRoleCard() else queryList(
        "SELECT player_role FROM copies WHERE id=?", arrayOf(copy)
    ) { PlayerRoleCard.decode(getString(0)) }.singleOrNull() ?: throw ApiError(404, "副本已删除")

internal fun SQLiteDatabase.writePlayerRole(copy: String, card: PlayerRoleCard) {
    val value = card.validated().encode()
    if (update("copies", values("player_role" to value), "id=?", arrayOf(copy)) != 1)
        throw ApiError(404, "副本已删除")
}

internal fun String.withPlayerRole(card: PlayerRoleCard): String =
    card.prompt().let { if (it.isEmpty()) this else listOf(this, it).filter(String::isNotBlank).joinToString("\n\n") }
