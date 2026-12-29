package com.example.ourworld.feature.ai.state

import org.json.JSONArray
import org.json.JSONObject

internal data class StateSnapshot(val json: String = "{}", val version: Long = 0)
internal data class StateOwner(val id: String, val name: String, val scope: StateScope, val snapshot: StateSnapshot) {
    val target get() = if (scope == StateScope.Scene) SCENE_TARGET else "角色:$name"
}
internal data class StateBaseline(val schema: StateSchema, val owners: List<StateOwner>)
internal data class StateChange(val target: String?, val op: String, val path: String, val value: Any?, val evidence: String)
internal data class StateWrite(val owner: StateOwner, val next: String)
internal data class StateCommit(
    val schema: StateSchema,
    val writes: List<StateWrite> = emptyList(),
    val problem: String? = null,
    val observed: List<StateOwner> = writes.map { it.owner },
)

// 在内存中校验并构造整批改动。一个非法操作即放弃整批，数据库只接收完整结果。
internal fun prepareStateCommit(baseline: StateBaseline, operations: List<StateChange>, reply: String, scene: String) =
    prepareStateCommit(baseline, operations, StateEvidence(reply, scene))

internal fun prepareStateCommit(baseline: StateBaseline, operations: List<StateChange>, evidence: StateEvidence): StateCommit {
    val actors = baseline.owners.filter { it.scope == StateScope.Role }
    val targets = baseline.owners.associateBy { it.target }
    val staged = linkedMapOf<StateOwner, JSONObject>()
    for (change in operations) {
        val owner = (if (change.target == null) actors.singleOrNull() else targets[change.target])
            ?: return StateCommit(baseline.schema, problem = "状态变更的目标不明确")
        val fields = baseline.schema.forScope(owner.scope)
        val exact = fields.firstOrNull { it.path == change.path }
        val parent = if (exact == null) fields.firstOrNull {
            it.kind == StateKind.List && change.path.substringBeforeLast('/', "") == it.path
        } else null
        val field = exact ?: parent ?: return StateCommit(baseline.schema, problem = "模型引用了框架外的状态路径")
        if (field.locked) return StateCommit(baseline.schema, problem = "模型试图修改仅限手动编辑的状态")
        if (!evidence.contains(change.evidence)) {
            return StateCommit(baseline.schema, problem = "状态变更缺少已发生的剧情依据")
        }
        // 多角色同场时，明确以他人名字开头的动作不能记到本角色名下。
        if (owner.scope == StateScope.Role && actors.size > 1) {
            val subject = actors.filter { change.evidence.trimStart().startsWith(it.name) }.maxByOrNull { it.name.length }
            if (subject != null && subject.id != owner.id) return StateCommit(baseline.schema, problem = "依据指向其他角色")
        }
        val values = staged.getOrPut(owner) { JSONObject(owner.snapshot.json) }
        if (!applyChange(values, field, parent != null, change)) {
            return StateCommit(baseline.schema, problem = "状态变更的类型、范围或操作无效")
        }
    }
    val writes = staged.mapNotNull { (owner, raw) ->
        // 通过声明顺序重建树，同时清理移除字段后留下的空对象。
        val fields = baseline.schema.forScope(owner.scope)
        val original = JSONObject(owner.snapshot.json)
        // 比较字段而非 JSON 键的顺序，同轮改回原值不应新建版本或撤回记录。
        if (fields.all { sameStateValue(original.stateValue(it.path), raw.stateValue(it.path)) }) null
        else StateWrite(owner, projectState(raw, fields).toString())
    }
    return StateCommit(baseline.schema, writes, observed = baseline.owners)
}

internal fun projectState(source: JSONObject, fields: List<StateField>): JSONObject = JSONObject().apply {
    for (field in fields) source.stateValue(field.path)?.let { putStateValue(field.path, it) }
}

internal fun sameStateValue(a: Any?, b: Any?): Boolean = when {
    a is Number && b is Number -> a.toDouble() == b.toDouble()
    a is JSONArray && b is JSONArray -> a.toString() == b.toString()
    else -> a == b
}

// 自动更新只合并完全重复的行或列表项，不推断近义词，保留手动输入和物品顺序。
internal fun distinctStateItems(items: List<String>): List<String> =
    items.map(String::trim).filter(String::isNotEmpty).distinct()

private fun normalizedValue(value: Any): Any = when (value) {
    is String -> distinctStateItems(value.lines()).joinToString("\n")
    is JSONArray -> JSONArray(distinctStateItems(List(value.length()) { value.getString(it) }))
    else -> value
}

private fun applyChange(values: JSONObject, field: StateField, listItem: Boolean, change: StateChange): Boolean {
    val current = values.stateValue(field.path)
    // 饮食是已发生的记录，单次模型更新不能覆盖此前的条目。允许手动校正和整段清空。
    if (field.id == "built-in:meals" && field.kind == StateKind.List) {
        if (change.op == "remove" || listItem && change.path.substringAfterLast('/') != "-") return false
        fun items(arr: JSONArray) = List(arr.length()) { arr.getString(it) }
        val old = (current as? JSONArray)?.let(::items).orEmpty()
        val added = when (val value = change.value) {
            is JSONArray -> if (StateKind.List.accepts(value)) items(value) else return false
            is String -> listOf(value)
            else -> return false
        }
        val all = JSONArray(distinctStateItems(old + added))
        if (!StateKind.List.accepts(all)) return false
        values.putStateValue(field.path, all)
        return true
    }
    if (!listItem) {
        if (change.op == "remove") {
            if (change.value != null) return false
            values.putStateValue(field.path, null)
            return true
        }
        val raw = change.value ?: return false
        if (!field.kind.accepts(raw)) return false
        val next = normalizedValue(raw)
        when (change.op) {
            "set" -> Unit // 新协议只需提交最终值，无须猜测数据库是否已有记录。
            "add" -> if (current != null) return sameStateValue(current, next)
            "replace" -> if (current == null) return false
            else -> return false
        }
        values.putStateValue(field.path, next)
        return true
    }

    // 兼容旧版按索引修改文字列表的协议。
    val list = current as? JSONArray ?: return false
    val items = MutableList(list.length()) { list.getString(it) }
    val segment = change.path.substringAfterLast('/')
    val index = when {
        segment == "-" && change.op == "add" -> items.size
        segment == "0" || segment.firstOrNull()?.let { it in '1'..'9' } == true -> segment.toIntOrNull()
        else -> null
    } ?: return false
    if (index !in 0..items.size || index == items.size && change.op != "add") return false
    val value = (change.value as? String)?.trim()
    when (change.op) {
        "add", "replace" -> {
            if (value.isNullOrEmpty() || value.length > 120) return false
            if (change.op == "replace") items[index] = value
            else if (items.none { it.trim() == value }) items.add(index, value)
        }
        "remove" -> if (change.value == null) items.removeAt(index) else return false
        else -> return false
    }
    val next = distinctStateItems(items)
    if (next.size > 24) return false
    values.putStateValue(field.path, JSONArray(next))
    return true
}


/** Mainline current-state generation: no evidence is requested or fabricated.
 * Verify the complete explicit writable frame and apply the same typed values
 * used by manual/scene operations, without changing their evidence policy. */
internal fun prepareCurrentStateCommit(baseline:StateBaseline,operations:List<StatePlanChange>,
                                       fullSnapshot:Boolean=false):StateCommit {
    val staged=linkedMapOf<StateOwner,JSONObject>()
    val seen=mutableSetOf<Pair<String,String>>()
    fun rejected(issue:StatePlanIssue)=StateCommit(baseline.schema,problem=issue.label)
    for(change in operations){
        val owner=baseline.owners.singleOrNull{it.target==change.target} ?:return rejected(StatePlanIssue.Target)
        val field=baseline.schema.fields.singleOrNull{it.scope==owner.scope && it.path==change.path}
            ?:return rejected(StatePlanIssue.Path)
        if(field.locked)return rejected(StatePlanIssue.Locked)
        if(!seen.add(owner.target to field.path))return rejected(StatePlanIssue.Duplicate)
        if (fullSnapshot && (change.op != "set" || !concreteStateValue(change.value)))
            return rejected(StatePlanIssue.Placeholder)
        if(change.op !in setOf("set","remove"))return rejected(StatePlanIssue.Operation)
        if(change.op=="remove" && (change.value!=null || field.id=="built-in:meals"))
            return rejected(StatePlanIssue.Operation)
        if(change.op=="set" && (change.value==null || !field.kind.accepts(change.value)))
            return rejected(StatePlanIssue.Type)
        val raw=staged.getOrPut(owner){JSONObject(owner.snapshot.json)}
        // Remove old placeholders from append-only meal history before adding real entries.
        if (fullSnapshot && field.id == "built-in:meals") {
            val old = raw.stateValue(field.path) as? JSONArray
            if (old != null) raw.putStateValue(field.path, JSONArray(
                (0 until old.length()).map { old.getString(it) }.filter(::concreteStateValue)))
        }
        if(!applyChange(raw,field,false,StateChange(owner.target,change.op,field.path,change.value,"")))
            return rejected(StatePlanIssue.Type)
    }
    // Recheck coverage before any write, including calls that bypass parsing.
    if(fullSnapshot) {
        val missing=missingCurrentStateFields(baseline,seen)
        if(missing.isNotEmpty()) return StateCommit(baseline.schema,problem=missingCurrentStateMessage(missing))
    }
    val writes=staged.mapNotNull{(owner,raw)->
        val fields=baseline.schema.forScope(owner.scope)
        val before=JSONObject(owner.snapshot.json)
        if(fields.all{sameStateValue(before.stateValue(it.path),raw.stateValue(it.path))})null
        else StateWrite(owner,projectState(raw,fields).toString())
    }
    return StateCommit(baseline.schema,writes,observed=baseline.owners)
}
