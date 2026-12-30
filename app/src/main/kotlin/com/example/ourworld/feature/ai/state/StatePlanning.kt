package com.example.ourworld.feature.ai.state

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.StringReader

internal const val FULL_CURRENT_STATE_RULE = "先为本轮正文准备每个角色完整、具体的状态，再由正文描写这一步。结合角色设定、轮初状态、已完成剧情，以及 currentTurn 中已发送的本轮输入。场景里明确发生的事记到对应角色；“我说”是用户已说的话，可引发在场角色的即时反应，但不能把话中的愿望、提问或假设记成已经发生。续写时根据已有剧情规划合理的下一步；若只是询问或没有变化，允许状态不变。没有初始资料时也要创作符合情境的具体初值，不用“未知”“不详”“待定”，只填本轮模板。"
internal const val FULL_CURRENT_STATE_PROTOCOL = "只返回一个 JSON 对象，按下方格式逐项填写 states 中的每个角色和字段。键名原样保留，类型标记替换为具体值。数值和真假使用 JSON 数字和布尔值，文字列表使用字符串数组，确实没有条目时填 []。不得省略、删除或新增字段。"
internal const val EXISTING_STATE_RULE = "旧状态是本轮的起点，不是必须照抄的答案。逐个角色、逐个字段判断：本轮行动或反应改变了什么，就填写变化后的具体值；没有改变的值原样保留，不为制造差异而改变衣着、身体或物品等。不要把尚未发生的计划提前记作事实。"
internal const val STATE_REPAIR_RULE = "上次状态未通过校验。请按给定格式重新生成完整 JSON，逐项检查类型、遗漏和占位值，缺少资料的字段由你创作具体内容。"

internal const val STATE_PLAN_RECEIVE_LIMIT = 16_000

/** A typed operation is applied only after the whole stateChanges packet passes validation. */
internal data class StatePlanChange(val target: String, val path: String, val op: String, val value: Any?)
internal data class StatePlan(val changes: List<StatePlanChange>)

// The read snapshot and boundaries must still be current before requesting/starting prose.
internal data class StatePlanGuard(
    val baseline: StateBaseline, val tail: Long, val cycle: Long,
    val recall: Boolean, val overviewVersion: Long, val summariesEnabled: Boolean,
    val contactRevision: Long, val selectedCopy: String?,
)

/**
 * Native constrained decoding schema, derived from the same explicit writable frame as
 * parseStatePlan. Group disjoint branches by scope and type rather than duplicating them
 * for every role. The provider's ordinary JSON-object mode does not receive this schema.
 */
internal fun statePlanSchema(baseline:StateBaseline):String=stateOperationSchema(baseline,"statePlan")
internal fun currentStateSchema(baseline:StateBaseline,fullSnapshot:Boolean=false):String=
    if (fullSnapshot) snapshotSchema(baseline) else stateOperationSchema(baseline,"stateChanges")

/** Every actual configured, unlocked pair. Never include the implicit manual overview. */
internal fun requiredCurrentStateFields(baseline:StateBaseline):List<Pair<String,String>> =
    baseline.owners.flatMap { owner ->
        baseline.schema.fields.filter { it.scope==owner.scope && !it.locked }.map { owner.target to it.path }
    }.distinct()

internal fun missingCurrentStateFields(baseline:StateBaseline,seen:Set<Pair<String,String>>):List<Pair<String,String>> =
    requiredCurrentStateFields(baseline).filterNot(seen::contains)

internal fun missingCurrentStateMessage(missing:List<Pair<String,String>>):String =
    "缺少必填状态字段 ${missing.size} 项：" +
        missing.groupBy({it.first},{it.second}).entries.joinToString("；") { (target,paths) ->
            "$target ${paths.joinToString("、")}"
        }

private fun valueSchema(kind:StateKind):JSONObject=when(kind) {
        StateKind.Text -> JSONObject().put("type","string").put("minLength",1).put("maxLength",1200)
        StateKind.Number -> JSONObject().put("type","number").put("minimum",-1_000_000_000).put("maximum",1_000_000_000)
        StateKind.Flag -> JSONObject().put("type","boolean")
        StateKind.List -> JSONObject().put("type","array").put("maxItems",24)
            .put("items",JSONObject().put("type","string").put("minLength",1).put("maxLength",120))
    }

private fun requiredObject(properties: JSONObject): JSONObject = JSONObject()
    .put("type", "object").put("properties", properties)
    .put("required", JSONArray(properties.keys().asSequence().toList()))
    .put("additionalProperties", false)

// Keep the provider JSON template and the on-device constraints in sync. A fixed
// object per owner makes duplicates and forgotten paths impossible in constrained mode.
private fun snapshotShape(baseline: StateBaseline, schema: Boolean): JSONObject {
    val targets = JSONObject()
    for (owner in baseline.owners) {
        val fields = JSONObject()
        for (field in baseline.schema.fields) {
            if (field.scope != owner.scope || field.locked) continue
            fields.put(field.path, if (schema) valueSchema(field.kind) else "<" + field.kind.title + ">")
        }
        if (fields.length() > 0) targets.put(owner.target, if (schema) requiredObject(fields) else fields)
    }
    val root = JSONObject().put("states", if (schema) requiredObject(targets) else targets)
    return if (schema) requiredObject(root) else root
}

internal fun snapshotTemplate(baseline: StateBaseline) = snapshotShape(baseline, false).toString()
private fun snapshotSchema(baseline: StateBaseline) = snapshotShape(baseline, true).toString()

private fun stateOperationSchema(baseline:StateBaseline,key:String):String {
    val unique=baseline.owners.groupBy { it.target }.values.mapNotNull { it.singleOrNull() }
    val variants=JSONArray()
    fun choices(values:List<String>)=JSONObject().put("type","string").put("enum",JSONArray(values))
    fun branch(targets:List<String>, paths:List<String>, op:String, kind:StateKind?) {
        if(targets.isEmpty() || paths.isEmpty()) return
        val properties=JSONObject().put("target",choices(targets)).put("path",choices(paths))
            .put("op",choices(listOf(op)))
        val required=JSONArray(listOf("target","path","op"))
        if(kind!=null) {
            properties.put("value",valueSchema(kind))
            required.put("value")
        }
        variants.put(JSONObject().put("type","object").put("properties",properties)
            .put("required",required).put("additionalProperties",false))
    }
    for(scope in StateScope.entries) {
        val targets=unique.filter { it.scope==scope }.map { it.target }
        val fields=baseline.schema.fields.filter { it.scope==scope && !it.locked }
        for(kind in StateKind.entries) branch(targets,fields.filter{it.kind==kind}.map{it.path},"set",kind)
        branch(targets,fields.filter{it.id!="built-in:meals"}.map{it.path},"remove",null)
    }
    val array=JSONObject().put("type","array")
    if(variants.length()==0) array.put("maxItems",0)
    else array.put("items",JSONObject().put("anyOf",variants))
    return JSONObject().put("type","object").put("properties",JSONObject().put(key,array))
        .put("required",JSONArray(listOf(key))).put("additionalProperties",false).toString()
}

private val planFence = Regex("(?is)^" + Regex.escape("```") + "(?:json)?[ \\t]*\\r?\\n(.*)\\r?\\n" + Regex.escape("```") + "$")

// Only a fixed category is returned to the UI; never expose a model's raw response or value.
internal enum class StatePlanIssue(val label:String) {
    Format("JSON 格式或字段结构不符合协议"),
    Target("目标角色或场景未声明、无法确定"),
    Path("状态字段未声明或已删除"),
    Locked("状态字段仅限手动编辑"),
    Duplicate("存在重复目标与字段或重复键"),
    Type("状态值类型或范围不符"),
    Operation("状态操作缺失或不被允许"),
    Missing("缺少必填状态字段"),
    Placeholder("状态含占位值或未填写具体内容"),
}
internal data class StatePlanParseResult(
    val plan:StatePlan?=null,val issue:StatePlanIssue?=null,
    val missing:List<Pair<String,String>> = emptyList(),
)
private class InvalidPlan(val issue:StatePlanIssue):Exception()
private fun planCheck(condition:Boolean,issue:StatePlanIssue) {
    if(!condition) throw InvalidPlan(issue)
}

/** Accept exactly one well-formed object and the exact explicit writable schema. */
internal fun parseStatePlan(raw: String, baseline: StateBaseline): StatePlan? = inspectStatePlan(raw,baseline).plan

internal fun inspectStatePlan(raw: String, baseline: StateBaseline) =
    inspectOperations(raw, baseline, current = false)

internal fun inspectCurrentStateChanges(raw: String, baseline: StateBaseline) =
    inspectOperations(raw, baseline, current = true)

private val placeholder = Regex(
    """(?:位置|地点|穿着|状态|动作|情况|信息)?(?:尚)?(?:未知|不详|不明(?:确)?|不清楚|不知道|未(?:知晓|说明|注明|提及|明确|提供|设置|设定|确定|填写|描述|指定|记录)|暂无(?:信息|资料|记录)?|待(?:定|补充|填写)|无(?:法确定|信息|资料)?|空|缺失|unknown|unspecified|undefined|null|none|n/?a|tbd|[?？…._—-]+|<[^<>]+>)(?:地点|位置|穿着|状态|动作|情况|信息)?""",
    RegexOption.IGNORE_CASE,
)

internal fun concreteStateValue(value: Any?): Boolean = when (value) {
    is String -> value.isNotBlank() && !placeholder.matches(value.trim().trimEnd('。', '！', '!').trim('（', '）', '(', ')').trim())
    is JSONArray -> (0 until value.length()).all { concreteStateValue(value.opt(it)) }
    else -> value is Number || value is Boolean
}

// Older versions could store placeholders. Do not present them as confirmed facts.
internal fun StateBaseline.generationReferences(): StateBaseline = copy(owners = owners.map { owner ->
    val data = JSONObject(owner.snapshot.json)
    for (field in schema.fields) {
        if (field.scope != owner.scope || field.locked) continue
        val value = data.stateValue(field.path) ?: continue
        if (concreteStateValue(value)) continue
        val valid = if (value is JSONArray) JSONArray().apply {
            for (i in 0 until value.length()) if (concreteStateValue(value.get(i))) put(value.get(i))
        }.takeIf { it.length() > 0 } else null
        data.putStateValue(field.path, valid)
    }
    owner.copy(snapshot = owner.snapshot.copy(json = data.toString()))
})

internal fun inspectFullCurrentStateChanges(raw: String, baseline: StateBaseline): StatePlanParseResult {
    val inspected = inspectCurrentStateChanges(raw, baseline)
    val changes = inspected.plan?.changes ?: return inspected
    val missing = missingCurrentStateFields(baseline, changes.map { it.target to it.path }.toSet())
    if (missing.isNotEmpty()) return StatePlanParseResult(issue = StatePlanIssue.Missing, missing = missing)
    val invalid = changes.filter { it.op != "set" || !concreteStateValue(it.value) }
    if (invalid.isNotEmpty()) return StatePlanParseResult(issue = StatePlanIssue.Placeholder,
        missing = invalid.map { it.target to it.path })
    return inspected
}

private fun StateBaseline.packetOwner(name: String): StateOwner = owners.singleOrNull {
    it.target == name || it.scope == StateScope.Role && (it.name == name || "角色：" + it.name == name)
} ?: throw InvalidPlan(StatePlanIssue.Target)

private fun JsonReader.readSnapshot(baseline: StateBaseline): List<StatePlanChange> = buildList {
    val owners = mutableSetOf<String>()
    beginObject()
    while (hasNext()) {
        val owner = baseline.packetOwner(nextName())
        planCheck(owners.add(owner.target), StatePlanIssue.Duplicate)
        val seen = mutableSetOf<String>()
        beginObject()
        while (hasNext()) {
            val key = nextName()
            val path = if (key.startsWith('/')) key else "/$key"
            val field = baseline.schema.fields.singleOrNull { it.scope == owner.scope && it.path == path }
                ?: throw InvalidPlan(StatePlanIssue.Path)
            planCheck(!field.locked, StatePlanIssue.Locked)
            planCheck(seen.add(path), StatePlanIssue.Duplicate)
            val value = planValue()
            planCheck(field.kind.accepts(value), StatePlanIssue.Type)
            add(StatePlanChange(owner.target, path, "set", value))
        }
        endObject()
    }
    endObject()
}

private fun inspectOperations(raw: String, baseline: StateBaseline, current: Boolean): StatePlanParseResult = try {
    require(raw.length in 1..STATE_PLAN_RECEIVE_LIMIT)
    val trimmed=raw.trim()
    val body=planFence.matchEntire(trimmed)?.groupValues?.get(1) ?: trimmed
    val seen=mutableSetOf<Pair<String,String>>()
    val fields=baseline.schema.fields
    val parsed=JsonReader(StringReader(body)).use { reader ->
        reader.isLenient=false
        // A complete bare array is an unambiguous alternate wrapper. Every member takes
        // the exact same schema verification path; no malformed or unknown entries are skipped.
        val bare=reader.peek()==JsonToken.BEGIN_ARRAY
        var hasJsonObjectMarker = false
        var snapshot = false
        if(!bare) {
            reader.beginObject()
            var key = reader.nextName()
            // Some JSON-mode providers echo the response_format marker alongside
            // the current-state packet. Accept only its exact, unique root spelling;
            // the retired statePlan protocol and individual operations stay strict.
            if (current && key == "type") {
                require(reader.planString() == "json_object")
                hasJsonObjectMarker = true
                key = reader.nextName()
            }
            snapshot = current && key == "states"
            require(snapshot || key == (if (current) "stateChanges" else "statePlan"))
        }
        val changes = if (snapshot) reader.readSnapshot(baseline) else {
            reader.beginArray()
            val entries = buildList {
                while(reader.hasNext()) {
                    reader.beginObject()
                    val keys=mutableSetOf<String>()
                    var target:String?=null
                    var path:String?=null
                    var op:String?=null
                    var value:Any?=null
                    while(reader.hasNext()) {
                        val key=reader.nextName()
                        planCheck(keys.add(key),StatePlanIssue.Duplicate)
                        when(key) {
                            "target" -> target=reader.planString()
                            "path" -> path=reader.planString()
                            "op" -> op=reader.planString()
                            "value" -> value=reader.planValue()
                            "set" -> if (current) value = reader.planValue() else throw InvalidPlan(StatePlanIssue.Format)
                            // Older models may echo a quotation. Never require, store or check it.
                            "evidence" -> if (current) reader.skipValue() else throw InvalidPlan(StatePlanIssue.Format)
                            else -> throw InvalidPlan(StatePlanIssue.Format)
                        }
                    }
                    reader.endObject()
                    // Some providers return {"set": value} instead of {"op":"set","value": value}.
                    // Reject conflicting forms rather than choosing one silently.
                    if ("set" in keys) {
                        planCheck("op" !in keys && "value" !in keys, StatePlanIssue.Duplicate)
                        op = "set"
                        keys.add("value")
                    }
                    val t=target ?: throw InvalidPlan(StatePlanIssue.Target)
                    val p=path ?: throw InvalidPlan(StatePlanIssue.Path)
                    // The observed bare-array variant omits op but explicitly specifies a typed value.
                    // This can only mean a provisional set, never a deletion or evidence-backed write.
                    val operation=op ?: if(!current && bare && "value" in keys && value!=null) "set" else throw InvalidPlan(StatePlanIssue.Operation)
                    val owner=baseline.packetOwner(t)
                    val field=fields.singleOrNull{it.scope==owner.scope && it.path==p} ?: throw InvalidPlan(StatePlanIssue.Path)
                    planCheck(!field.locked,StatePlanIssue.Locked)
                    planCheck(seen.add(owner.target to p),StatePlanIssue.Duplicate)
                    when(operation) {
                        "set" -> planCheck("value" in keys && value!=null && field.kind.accepts(value),StatePlanIssue.Type)
                        "remove" -> planCheck("value" !in keys && field.id!="built-in:meals",StatePlanIssue.Operation)
                        else -> throw InvalidPlan(StatePlanIssue.Operation)
                    }
                    add(StatePlanChange(owner.target,p,operation,value))
                }
            }
            reader.endArray()
            entries
        }
        if(!bare) {
            if (current && !hasJsonObjectMarker && reader.hasNext()) {
                // Equally valid JSON member order. A second marker, extra key or
                // repeated stateChanges array is still rejected by the end check.
                require(reader.nextName() == "type")
                require(reader.planString() == "json_object")
            }
            require(!reader.hasNext())
            reader.endObject()
        }
        require(reader.peek()==JsonToken.END_DOCUMENT)
        StatePlan(changes)
    }
    StatePlanParseResult(plan=parsed)
} catch(failure:InvalidPlan) {
    StatePlanParseResult(issue=failure.issue)
} catch(_:Exception) {
    StatePlanParseResult(issue=StatePlanIssue.Format)
}

private fun JsonReader.planString():String {
    require(peek()==JsonToken.STRING)
    return nextString()
}

private fun JsonReader.planValue():Any=when(peek()) {
    JsonToken.STRING -> nextString()
    JsonToken.NUMBER -> nextString().let { it.toLongOrNull() ?: it.toDoubleOrNull()
        ?.also{n->planCheck(n.isFinite(),StatePlanIssue.Type)} ?: throw InvalidPlan(StatePlanIssue.Type) }
    JsonToken.BOOLEAN -> nextBoolean()
    JsonToken.BEGIN_ARRAY -> {
        beginArray()
        val values=buildList {
            while(hasNext()){
                planCheck(size<24 && peek()==JsonToken.STRING,StatePlanIssue.Type)
                add(planString())
            }
        }
        endArray()
        JSONArray(values)
    }
    else -> throw InvalidPlan(StatePlanIssue.Type)
}
