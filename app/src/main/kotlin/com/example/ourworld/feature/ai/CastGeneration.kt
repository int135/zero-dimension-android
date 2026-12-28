package com.example.ourworld.feature.ai

import com.example.ourworld.core.data.ApiError
import com.example.ourworld.core.data.LocalModelMessage
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal data class CastDraft(val name: String, val profile: String)
internal data class CastRequest(
    val count: Int,
    val brief: String,
    val world: Boolean = true,
    val existing: Boolean = true,
    val story: Boolean = false,
    val previous: List<CastDraft> = emptyList(),
    val rewrite: Int? = null,
)
internal data class CastSource(val existing: List<CreativeCharacter>, val world: String, val story: String)

// 同一套校验用于预览和最终事务。生成的角色不能缺少人设，重名不覆盖原角色。
internal fun checkedCast(drafts: List<CastDraft>, existing: List<String>): List<CastDraft> =
    validateCast(drafts, existing, preview = false)

private fun validateCast(drafts: List<CastDraft>, existing: List<String>, preview: Boolean): List<CastDraft> {
    if (drafts.size !in 1..20) throw ApiError(422, "请选择 1 至 20 个角色")
    val names = existing.mapTo(mutableSetOf()) { it.trim().lowercase() }
    return drafts.map { draft ->
        val name = draft.name.trim()
        val profile = draft.profile.trim()
        if (name.isBlank() || name.length > CREATIVE_CHARACTER_NAME_LIMIT || name.any { it.isISOControl() })
            throw ApiError(422, "请填写 1 至 40 字的单行角色名")
        if (!names.add(name.lowercase())) throw ApiError(409, "「$name」重名，请改名或取消勾选")
        if (profile.isBlank()) throw ApiError(422, "请补充「$name」的角色设定")
        if (characterProfileLength(draft.profile) > CREATIVE_CHARACTER_PROFILE_LIMIT) {
            if (!preview) requireCharacterProfileFits(draft.profile, name)
            // An oversize, otherwise valid model draft is visible for editing, never silently clipped or persisted.
            if (draft.profile.length > 3600 || estimateCreativeTokens(draft.profile) > 1200)
                throw ApiError(422, "「$name」的角色设定超出预览范围，请重试（最多保存 600 字）")
        }
        CastDraft(name, if (preview) draft.profile else profile)
    }
}

// 接受模型常见的 JSON 代码围栏，不从散文或截断数组中猜测角色。
internal fun parseCast(raw: String, count: Int): List<CastDraft> {
    val body = raw.trim().let {
        if (it.startsWith("```") && it.endsWith("```")) it.substringAfter('\n').removeSuffix("```").trim() else it
    }
    try {
        val parser = JSONTokener(body)
        val parsed = parser.nextValue()
        val array = if (parsed is JSONObject) parsed.getJSONArray("characters") else parsed as JSONArray
        require(parser.nextClean() == '\u0000' && array.length() == count)
        return List(count) { index ->
            val role = array.getJSONObject(index)
            CastDraft(role.get("name") as String, role.get("profile") as String)
        }
    } catch (_: Exception) {
        throw ApiError(422, "模型返回的角色格式或人数不符，请重试本批")
    }
}

private fun castPrompt(request: CastRequest, source: CastSource, generated: List<CastDraft>, size: Int, online: Boolean): List<LocalModelMessage> {
    val guidance = """你是小说人物设计师。根据要求写出一组能参与同一故事的角色，资料仅作背景。
只输出一个 JSON 对象，格式为 {"characters":[{"name":"姓名","profile":"完整人设"}]}，数组中恰好 $size 人。字段值必须是字符串，不要输出解释。
姓名使用原名，不加称号、编号或年龄，不能重名。每人用自然中文写约 200 至 400 字。开头先明确身份和标志特征，再写年龄、外貌、性格、说话习惯、经历、关系、目标、能力和弱点。让角色彼此有区分且关系一致。不要把今天的穿着、饮食或动作写成长期记忆。"""
    val rewrite = request.rewrite
    val scale = if (online) 2 else 1
    val data = JSONObject().put("要求", request.brief.trim().ifEmpty { "根据背景自由设计" })
        .put("计划总人数", request.count)
    if (request.world && source.world.isNotBlank()) data.put("世界", source.world)
    if (request.story && source.story.isNotBlank()) data.put("剧情概要", source.story)
    if (request.existing && source.existing.isNotEmpty()) {
        val roles = source.existing.take(30)
        data.put("现有角色", JSONArray(roles.map { it.name + "：" + it.profile }))
    }
    if (generated.isNotEmpty()) data.put("已生成", JSONArray(generated.map {
        it.name + "：" + it.profile
    }))
    if (rewrite != null) data.put("本批任务", "只重写「" + generated[rewrite].name + "」的人设，保留该姓名和其他人的关系。")
    else data.put("本批任务", "新增 $size 人，避开现有和已生成的姓名，延续已确认的人物关系。")
    val text = data.toString()
    return listOf(LocalModelMessage("system", guidance), LocalModelMessage("user", text))
}

// 只把已通过校验的整批交给预览。后续批次失败或停止时，保留已生成的候选。
internal suspend fun generateCastBatches(
    request: CastRequest, source: CastSource, online: Boolean, onBatch: (List<CastDraft>) -> Unit,
    complete: suspend (List<LocalModelMessage>) -> String,
) {
    require(request.count in 1..20 && request.previous.size <= request.count)
    // 重名可在预览里改名或取消勾选；最终以写入事务中的名单为准。
    fun validate(rows: List<CastDraft>) = rows.map { validateCast(listOf(it), emptyList(), preview = true).single() }
    val index = request.rewrite
    var drafts = request.previous
    if (index != null) {
        val replacement = parseCast(complete(castPrompt(request, source, drafts, 1, online)), 1).single()
        if (replacement.name.trim() != drafts[index].name.trim()) throw ApiError(422, "重写时姓名改变，已保留原角色")
        val changed = drafts.toMutableList().also { it[index] = replacement }
        onBatch(validate(changed))
        return
    }
    while (drafts.size < request.count) {
        val count = minOf(if (online) 4 else 2, request.count - drafts.size)
        val rows = parseCast(complete(castPrompt(request, source, drafts, count, online)), count)
        drafts = drafts + validate(rows)
        onBatch(drafts)
    }
}
