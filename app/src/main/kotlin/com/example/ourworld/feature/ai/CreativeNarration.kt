package com.example.ourworld.feature.ai

// 全部副本新生成正文的默认排版与视角。不改变外层数据格式，不重排历史正文。
internal const val DEFAULT_PROSE_LAYOUT = "正文默认排版（作者另有明确排版要求时从其要求）：旁白、动作和说话提示与对白分段。角色实际说出口的话用中文双引号“”括起，每次发言独占一个自然段，段间空一行。没有对白时不加台词。" +
    "\n正文默认视角（作者另有明确视角要求时从其要求）：以用户本人为“我”的第一人称视角叙述，其他角色不是旁白中的“我”；提及其他角色时，非必要一律用角色名指代。引号内的对白按实际说话人自然使用“我”和“你”。"

// 从左至右取完整姓名。“林安然”不能同时算作点到了“林安”。
internal fun mentionedNames(text: CharSequence, names: List<String>): Set<String> {
    if (text.isEmpty() || names.isEmpty()) return emptySet()
    val byFirst = names.filter { it.isNotBlank() }.sortedByDescending { it.length }
        .groupBy { it.first().lowercaseChar() }
    val found = linkedSetOf<String>()
    var index = 0
    while (index < text.length) {
        val name = byFirst[text[index].lowercaseChar()]?.firstOrNull { text.startsWith(it, index, ignoreCase = true) }
        if (name != null) found.add(name)
        index += name?.length ?: 1
    }
    return found
}

// 关联私信也要按完整名字筛选，避免把同名前缀的另一个角色带进来。
internal fun List<CreativeCharacter>.mentionedIds(text: String): List<String> {
    val matches = mentionedNames(text, map { it.name })
    return filter { it.name in matches }.map { it.id }
}

// 只认明确的称呼或场景里指定的发言人，不把上一轮的说话人当成默认角色。
internal fun addressedSpeaker(cards: List<CreativeCharacter>, input: CreativeInput?): String? {
    if (input == null) return null
    val names = cards.map { it.name }
    val scene = mentionedNames(input.scene, names)
    val assigned = scene.singleOrNull()?.takeIf { name ->
        listOf("只让", "请", "由", "让").any { prefix ->
            val after = input.scene.substringAfter("$prefix$name", "").trimStart()
            listOf("回答", "回应", "接话", "开口", "说", "发言", "解释").any { after.startsWith(it) }
        }
    }
    if (assigned != null) return assigned
    val speech = input.dialogue.trimStart().removePrefix("@")
    val name = mentionedNames(speech, names).singleOrNull() ?: return null
    if (!speech.startsWith(name) || scene.any { it != name }) return null
    return name.takeIf { speech.getOrNull(name.length)?.let { c -> c in "，,！!：:？? " } == true }
}

// 身份提示放在历史、状态协议之后。使用当前副本原名，不引入示例人物。
internal fun novelDirectionSections(cards: List<CreativeCharacter>, input: CreativeInput?, addressed: String?): CreativePromptSections {
    if (cards.size < 2) return CreativePromptSections()
    val speech = input?.dialogue.orEmpty()
    val focus = mentionedNames(input?.scene.orEmpty() + "\n" + speech, cards.map { it.name })
    val cast = if (cards.size <= 6) cards else cards.sortedByDescending { it.name in focus }.take(6)
    val intro = "【本轮小说正文】你是执笔者，不扮演其中任何一人。读者即故事中的“我”，独立于以下角色。"
    val mapping = buildString {
        for (role in cast) {
            append("角色原名「").append(role.name).append("」")
            if (role.profile.isNotBlank()) append("对应").append(role.profile)
            appendLine()
        }
        if (addressed != null) appendLine("本轮指定回应者为「$addressed」，请用「$addressed」的姓名引出其动作和台词。按场景安排其回应。")
    }.trimEnd()
    val directions = buildString {
        appendLine("写连贯小说段落。人物出场和切换时以对应的完整姓名起笔，明确谁在行动、谁在说话。姓名、身份、经历、物品不得互换。")
        appendLine("旁白一律用“我”指用户，不用第二人称。用姓名和动作引出台词。不要裸写台词、角色标签或照抄历史中的错称。")
        append("旁白从我的眼睛看出去，用“向我走来”“看着我”“落在我身上”等自然表述。默认全篇中文。对比不同角色时，用姓名和动词说清谁做什么、谁使用什么，保持各自的说话习惯。")
    }
    return CreativePromptSections("$intro\n$mapping\n$directions", intro.replace("以下角色", "【本轮小说角色映射】中的角色") + "\n$directions", "【本轮小说角色映射】\n$mapping")
}

internal fun novelDirection(cards: List<CreativeCharacter>, input: CreativeInput?, addressed: String?): String =
    novelDirectionSections(cards, input, addressed).legacy

// Keep the same role-name/profile mapping and explicit responder, but omit the old multi-role prose rules.
internal fun mainlineNovelSections(cards: List<CreativeCharacter>, input: CreativeInput?, addressed: String?): CreativePromptSections =
    novelDirectionSections(cards, input, addressed).data.let { CreativePromptSections(legacy = it, data = it) }

// 职业、分工和工具依赖人设，即使同一句问了当前状态，也需要完整的角色上下文。
internal val identityQuestion = Regex("""身份|姓名|名字|哪位|是谁|负责|职业|专业|擅长|分工|工作|工具|做什么的|干什么的""")

// 只处理旁白中的单数称呼。按短句跨分片识别引号，台词、复数、成语及歧义句不自动换人。
internal class NovelProse(private val respondent: String?) {
    private val quotes = mutableListOf<Char>()
    private val clause = StringBuilder()
    private var directSpeech = false
    private var opening = true
    private var previous = '\u0000'

    private fun flush(out: StringBuilder) {
        if (clause.isEmpty()) return
        val raw = clause.toString()
        clause.clear()
        val text = when {
            '你' !in raw -> raw
            opening && respondent != null && reversed.containsMatchIn(raw) ->
                raw.replaceFirst("我", respondent).replace(singular, "我")
            '我' in raw || raw.trimStart().startsWith("你好") || raw.trimStart().startsWith("你们") -> raw
            // 没有说话提示的短问句可能是裸台词，不能把“你是谁？”改成“我是谁？”。
            raw.trimStart().startsWith("你") && raw.lastOrNull() in listOf('？', '?', '！', '!') -> raw
            else -> raw.replace(singular, "我")
        }
        if (text.isNotBlank()) opening = false
        out.append(text)
    }

    fun accept(chunk: String): String = buildString {
        for (c in chunk) {
            // 英文单词中的撇号不是台词边界。
            val apostrophe = c == '\'' && previous.isLetter() && previous.code < 128 && quotes.lastOrNull() != '\''
            val closer = when (c) {
                '“' -> '”'
                '‘' -> '’'
                '「' -> '」'
                '『' -> '』'
                '"' -> '"'
                '\'' -> if (apostrophe) null else '\''
                else -> null
            }
            when {
                quotes.lastOrNull() == c -> {
                    quotes.removeAt(quotes.lastIndex)
                    if (quotes.isEmpty()) directSpeech = false
                    append(c)
                }
                closer != null -> {
                    flush(this)
                    quotes.add(closer)
                    opening = false
                    append(c)
                }
                quotes.isNotEmpty() -> append(c)
                directSpeech -> {
                    append(c)
                    if (c in "。！？\n") directSpeech = false
                }
                else -> {
                    clause.append(c)
                    if (c in "，,。！？；：:\n" || clause.length >= 80) flush(this)
                    if (c in "：:") directSpeech = true
                }
            }
            previous = c
        }
    }

    fun finish(): String = buildString { flush(this) }

    private companion object {
        val singular = Regex("""你(?!们|我|来我往|追我赶|死我活|好[啊呀！!，,。])""")
        val reversed = Regex("""^\s*我(?:抬眼|轻轻|转身|微笑着|笑着)?(?:看着|看向|望着|望向|对|朝|向|走向|转向)你(?!们)""")
    }
}

// 状态问答已有唯一角色归属。把短答作为该人物的台词保存，避免裸露的“我”在下一轮变成旁白。
internal fun namedAnswer(name: String, raw: String): String {
    val reply = raw.trim()
    if (reply.isEmpty()) return ""
    val speech = reply.removePrefix("${name}答道：").removePrefix("$name：").removePrefix("$name:").trim()
        .removeSurrounding("“", "”").removeSurrounding("\"").removeSurrounding("「", "」").removeSurrounding("‘", "’")
    return "${name}答道：\n\n“$speech”"
}
