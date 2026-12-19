package com.example.ourworld.feature.ai

internal class SceneMemoryUpdate(
    val character: CreativeCharacter,
    private val apply: (CreativeCharacterMemory) -> CreativeCharacterMemory,
) {
    fun change(): CharacterMemoryChange? {
        val updated = apply(character.memory)
        return if (updated == character.memory) null else CharacterMemoryChange(character.id, character.memory, updated)
    }
}

private const val colors = "黑|白|红|蓝|黄|绿|灰|粉|紫|棕|橙|褐"
private const val upperGarments = "衣服|上衣|外套|卫衣|衬衫|风衣|大衣|毛衣|针织衫|夹克|背心|披风|斗篷|雨衣|制服|睡衣|长袍|短袖|长袖|T恤|衣"
private const val garments = "$upperGarments|裤子|短裤|长裤|裙子|连衣裙|裙|鞋子|鞋|袜子|袜|帽子|帽|围巾|手套"
private const val putOn = "穿上|穿了|穿着|套上|套了|披上|围好|围上|围着|戴好|戴上|戴着|系好|系上|穿|套|围|戴"
private const val remove = "脱掉|脱下|脱去|脱了|褪下|褪去|摘下|摘掉|解下|取下|脱"
private const val change = "更换|换上|换成|换穿|换回|改穿|换"
private val builtInWardrobe = WardrobeWords("$putOn|$remove|$change".split('|'), garments.split('|'))

private val outfitAction = Regex(
    """(?:再|也|接着)?\s*($putOn|$remove|$change)\s*(?:(?:一|这|那)?[件套条双顶])?\s*([\p{IsHan}a-zA-Z0-9-]{0,15}?(?:$garments))""",
)
private val outfitRefusal = Regex("""(?:并未|还没|没有|没能|拒绝|不肯|不能|不愿|没)\s*(?:$putOn|$remove|$change)""")
private val wearAction = Regex(putOn)
private val removeAction = Regex(remove)
private val changeAction = Regex(change)
private val extraClothingAction = Regex("""(?:再|然后|接着|随后)(?:给|帮|穿|脱|换|戴|围)|(?:想|要不要|如果)(?:给|帮|穿|脱|换)""")
private val layerSeparator = Regex("""[、，,；;\n＋+]+|(?:外面|外层|外)套着|搭配|以及|(?:和|与|及)(?=(?:$colors)色?)""")
private val garmentPrefix = Regex("""^(?:身上穿着|身穿|还穿着|穿着|穿了|套着|围着|戴着|系着|一件|件|外层是)\s*""")
private val garmentNote = Regex("""[（(].*$""")
private val genericColorGarment = Regex("""^($colors)色?的?(?:衣服|衣)$""")
private val garmentColor = Regex("""^(深|浅|亮)?($colors)色?""")
private val upperGarment = Regex("""(?:$upperGarments)$""")
private val knownGarment = Regex("""(?:$garments)$""")
private val clothingInProse = Regex("""穿|脱|衣|裙|裤|服装|服饰|外套|卫衣|夹克|背心|披风|鞋|袜|帽|围巾|手套""")
private val unknownOutfits = setOf("未记录其他穿搭", "未记录", "未知", "暂无", "无", "无衣物")
private val genericAccessories = setOf("围巾", "帽子", "帽", "手套")
private const val NO_OTHER_OUTFIT = "未记录其他穿搭"
private val apparelGroups = listOf(
    Regex("(?:毛衣|短袖|长袖|衬衫|卫衣|针织衫|上衣|T恤|背心)$"),
    Regex("(?:外套|风衣|大衣|夹克|披风|斗篷|雨衣)$"),
    Regex("(?:裤子|短裤|长裤|裙子|裙)$"),
    Regex("(?:鞋子|鞋)$"), Regex("(?:袜子|袜)$"), Regex("(?:帽子|帽)$"), Regex("围巾$"), Regex("手套$"),
)

internal fun isSingleClothingItem(value: String): Boolean =
    value.none { it == '：' || it == ':' } && !layerSeparator.containsMatchIn(value)

// 分区场景中的明确穿脱是用户写定的动作，可在本机更新已登记角色的衣物层。
internal fun sceneOutfitUpdate(
    scene: String,
    reply: CharSequence,
    characters: List<CreativeCharacter>,
    frame: List<CharacterMemoryField>,
    nearby: List<CreativeMessage>,
): SceneMemoryUpdate? {
    if (scene.isBlank() || outfitRefusal.containsMatchIn(reply)) return null
    val input = wardrobeScene(scene, characters)
    val target = input.character ?: characters.singleOrNull() ?: lastNamedCharacter(characters, nearby) ?: return null
    val keyword = builtInWardrobe.match(input.action) { wardrobeOperation(it.actionWord) }
    if (keyword != null) {
        val operation = wardrobeOperation(keyword.actionWord) ?: return null
        return sceneClothingUpdate(target, frame, keyword.garment, operation, keyword = keyword)
    }
    val action = outfitAction.matchEntire(input.action) ?: return null
    val (verb, garment) = action.destructured
    if (extraClothingAction.containsMatchIn(garment)) return null
    val operation = wardrobeOperation(verb) ?: return null
    return sceneClothingUpdate(target, frame, garment, operation)
}

internal fun wardrobeOperation(word: String): CreativeMemoryOperation? = when {
    removeAction.matches(word) -> CreativeMemoryOperation.Remove
    changeAction.matches(word) -> CreativeMemoryOperation.Change
    wearAction.matches(word) -> CreativeMemoryOperation.Wear
    else -> null
}

// 自定义衣物和内置穿脱共用当前穿着的更新方式，自定义规则按用户填写的衣物匹配。
internal fun sceneClothingUpdate(
    target: CreativeCharacter,
    frame: List<CharacterMemoryField>,
    garment: String,
    operation: CreativeMemoryOperation,
    custom: Boolean = false,
    keyword: WardrobeKeywordHit? = null,
): SceneMemoryUpdate? {
    val outfitFields = frame.filter { it.title in clothingLabels }
    if (!custom && outfitFields.size > 1) return null
    val summary = target.memory.summary
    val recorded = target.memory.currentClothing
    // 概述里的衣物和自定义穿搭同时存在时，采用当前优先的值。
    val outfitField = outfitFields.singleOrNull()?.takeIf {
        it.id in target.memory.fieldsAfterSummary || (target.memory.snapshot == null && !target.memory.hasClothingState)
    }
    val current = if (outfitField != null) target.memory[outfitField.id] else {
        // 散文可能已描述身上的衣物，无法安全拆层时交给模型结合旧状态整理。
        if (!custom && recorded == null && clothingInProse.containsMatchIn(summary)) return null
        recorded.orEmpty()
    }
    val layers = current.takeUnless { it in unknownOutfits }.orEmpty()
        .split(layerSeparator).map(String::trim).filter(String::isNotEmpty)
    val wanted = outfitKey(garment)
    val exact = layers.indices.filter { outfitKey(layers[it]) == wanted }
    // “围巾”可指已明确记载的唯一围巾，保留其原来的颜色等细节。
    val accessoryMatches = if ((!custom && wanted in genericAccessories) || wanted == keyword?.itemWord) {
        layers.indices.filter { outfitKey(layers[it]).endsWith(wanted) }
    } else emptyList()
    val matches = exact.ifEmpty {
        if (accessoryMatches.isNotEmpty()) return@ifEmpty accessoryMatches
        if (custom) return@ifEmpty emptyList()
        val color = garmentColor.find(wanted)?.groupValues?.get(2)
        if (color == null || !upperGarment.containsMatchIn(wanted)) emptyList()
        else layers.indices.filter { index ->
            val layer = outfitKey(layers[index])
            (wanted.endsWith("衣服") || layer.endsWith("衣服")) &&
                garmentColor.find(layer)?.groupValues?.get(2) == color && upperGarment.containsMatchIn(layer)
        }
    }
    val next = if (operation == CreativeMemoryOperation.Change) {
        changedClothing(layers, garment, wanted, exact, keyword) ?: return null
    } else if (operation == CreativeMemoryOperation.Remove) {
        // 脱掉一件衣服时保留其余层。多件都可能符合时交给原有模型提取。
        when {
            matches.size == 1 -> layers.filterIndexed { position, _ -> position != matches.single() }
                .joinToString("、").ifEmpty { NO_OTHER_OUTFIT }
            matches.isEmpty() && (custom || layers.isNotEmpty() && layers.all { knownGarment.containsMatchIn(outfitKey(it)) }) -> current
            else -> return null
        }
    } else if (exact.isNotEmpty() || accessoryMatches.size == 1) {
        current
    } else if (accessoryMatches.size > 1) {
        return null
    } else {
        (layers + garment).joinToString("、")
    }
    if (next.length > CHARACTER_MEMORY_LIMIT) return null
    return SceneMemoryUpdate(target) { memory ->
        // 自定义规则的写入目标是衣物概述，旧的同类要素继续保留为参考。
        if (outfitField != null && !custom) memory.with(outfitField.id, next)
        else if (next.isBlank() && recorded == null) memory
        else memory.withStateValue(stateEntry(memory.nextStateId, "衣物", next)).let { updated ->
            if (custom) updated.copy(fieldsAfterSummary = updated.fieldsAfterSummary - outfitFields.map { it.id }.toSet())
            else updated
        }
    }
}

// 优先换掉场景中点名的旧衣物。省略旧衣物时，只替换同类的唯一一件。
private fun changedClothing(
    layers: List<String>, garment: String, wanted: String, exact: List<Int>, keyword: WardrobeKeywordHit?,
): String? {
    val previous = keyword?.previousGarment?.let(::outfitKey)
    val itemWord = keyword?.itemWord
    val group = apparelGroups.firstOrNull { it.containsMatchIn(wanted) }
    val keys = layers.map(::outfitKey)
    val sameSlot = if (previous != null) {
        keys.indices.filter { keys[it] == previous }.ifEmpty {
            if (previous == keyword.previousItemWord) keys.indices.filter { keys[it].endsWith(previous) } else emptyList()
        }
    } else {
        if (exact.isNotEmpty()) return layers.joinToString("、")
        keys.indices.filter { group?.containsMatchIn(keys[it]) ?: (itemWord != null && keys[it].endsWith(itemWord)) }
    }
    if (sameSlot.size > 1 || (sameSlot.isEmpty() && previous != null && exact.isEmpty()) ||
        (sameSlot.isEmpty() && group == null && layers.isNotEmpty() && exact.isEmpty())
    ) return null
    val remaining = layers.filterIndexed { index, _ -> index !in sameSlot }
    return (if (exact.any { it !in sameSlot }) remaining else remaining + garment).joinToString("、")
}

internal fun refusedClothingChange(reply: CharSequence): Boolean = outfitRefusal.containsMatchIn(reply)

internal data class WardrobeScene(val character: CreativeCharacter?, val action: String)
private val sceneContinuation = Regex("""^(?:(?:再|也|接着|然后|随后)\s*)+""")

// 识别点名的角色和独立动作，否定或假设等额外语境不会被当作动作词的一部分。
internal fun wardrobeScene(scene: String, characters: List<CreativeCharacter>): WardrobeScene {
    val statement = ruleScene(scene).replaceFirst(sceneContinuation, "")
    val explicit = characters.mapNotNull { character ->
        listOf("给", "帮", "为", "让", "").asSequence().map { it + character.name }
            .firstOrNull { statement.startsWith(it, ignoreCase = true) }?.let { character to it }
    }.maxByOrNull { it.second.length }
    val action = if (explicit == null) statement else statement.substring(explicit.second.length).trimStart(' ', '，', ',')
    return WardrobeScene(explicit?.first, action.replaceFirst(sceneContinuation, ""))
}

private fun outfitKey(value: String): String {
    val normalized = garmentPrefix.replaceFirst(garmentNote.replaceFirst(value.trim(), ""), "").trim().trimEnd('。', '.')
    val color = genericColorGarment.matchEntire(normalized)?.groupValues?.get(1)
    return if (color == null) normalized else color + "色衣服"
}

internal fun lastNamedCharacter(
    characters: List<CreativeCharacter>,
    nearby: List<CreativeMessage>,
): CreativeCharacter? =
    nearby.asReversed().asSequence().filter { it.role == "user" }
        .map { message -> characters.filter { message.text.contains(it.name, ignoreCase = true) } }
        .firstOrNull { it.isNotEmpty() }?.singleOrNull()

