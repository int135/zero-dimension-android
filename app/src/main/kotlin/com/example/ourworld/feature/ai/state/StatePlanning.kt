package com.example.ourworld.feature.ai.state

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.StringReader

internal const val CURRENT_STATE_RULE = "逐个角色生成当前状态。参考已有角色设定、已完成剧情和概要，以最新进展为准，未变化的字段保留原值。空状态需要初始化，首次填写也算变化；没有参考文本时自行生成合理的初始状态。"
internal const val CURRENT_STATE_PROTOCOL = "只返回 JSON 对象，stateChanges 为数组。每项照抄可写的 target 和 path，op 为 set 时提供符合字段类型的完整 value，remove 时省略 value。同一角色同一字段只提交一次。仅在没有可写字段或无需初始化且无变化时返回空数组。"

internal const val FULL_CURRENT_STATE_RULE = "每轮根据已有角色设定、剧情、概要和当前状态，逐个角色整理所有可写状态字段。已变化的字段更新，未变化的沿用原值；没有参考信息时合理初始化。"
internal const val FULL_CURRENT_STATE_PROTOCOL = "只返回 JSON 对象，stateChanges 为数组。每个可写 target 和 path 必须出现且仅出现一次，set 时提供符合类型的完整 value，需要清除时使用 remove。仅在没有可写字段时返回空数组。"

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
    stateOperationSchema(baseline,"stateChanges",fullSnapshot)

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

private fun stateOperationSchema(baseline:StateBaseline,key:String,fullSnapshot:Boolean=false):String {
    val unique=baseline.owners.groupBy { it.target }.values.mapNotNull { it.singleOrNull() }
    val variants=JSONArray()
    fun choices(values:List<String>)=JSONObject().put("type","string").put("enum",JSONArray(values))
    fun valueSchema(kind:StateKind):JSONObject=when(kind) {
        StateKind.Text -> JSONObject().put("type","string").put("minLength",1).put("maxLength",1200)
        StateKind.Number -> JSONObject().put("type","number").put("minimum",-1_000_000_000).put("maximum",1_000_000_000)
        StateKind.Flag -> JSONObject().put("type","boolean")
        StateKind.List -> JSONObject().put("type","array").put("maxItems",24)
            .put("items",JSONObject().put("type","string").put("minLength",1).put("maxLength",120))
    }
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
    if(fullSnapshot) {
        // Cardinality is supported by the native JSON-schema decoder. It cannot
        // prove pair uniqueness/coverage; the app independently checks both.
        val count=requiredCurrentStateFields(baseline.copy(owners=unique)).size
        array.put("minItems",count).put("maxItems",count)
    }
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

/** Mainline only: complete legal operations are required before any DB staging. */
internal fun inspectFullCurrentStateChanges(raw:String,baseline:StateBaseline):StatePlanParseResult {
    val inspected=inspectCurrentStateChanges(raw,baseline)
    val changes=inspected.plan?.changes ?: return inspected
    val missing=missingCurrentStateFields(baseline,changes.map { it.target to it.path }.toSet())
    return if(missing.isEmpty()) inspected else StatePlanParseResult(issue=StatePlanIssue.Missing,missing=missing)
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
            require(key == (if (current) "stateChanges" else "statePlan"))
        }
        reader.beginArray()
        val changes=buildList {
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
                        // Older models may echo a quotation. Never require, store or check it.
                        "evidence" -> if (current) reader.skipValue() else throw InvalidPlan(StatePlanIssue.Format)
                        else -> throw InvalidPlan(StatePlanIssue.Format)
                    }
                }
                reader.endObject()
                val t=target ?: throw InvalidPlan(StatePlanIssue.Target)
                val p=path ?: throw InvalidPlan(StatePlanIssue.Path)
                // The observed bare-array variant omits op but explicitly specifies a typed value.
                // This can only mean a provisional set, never a deletion or evidence-backed write.
                val operation=op ?: if(!current && bare && "value" in keys && value!=null) "set" else throw InvalidPlan(StatePlanIssue.Operation)
                val owner=baseline.owners.singleOrNull {
                    it.target==t || it.scope==StateScope.Role && (it.name==t || "角色："+it.name==t)
                } ?: throw InvalidPlan(StatePlanIssue.Target)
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
