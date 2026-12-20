package com.example.write.world

import com.example.ourworld.feature.ai.state.*

internal const val WORLD_MEMORY_GUIDE = """
角色记忆已开启。只输出一个对象 {"replies":[{"name":"角色原名","text":"本人的动作和台词","state":""}],"stateChanges":[]}。stateChanges 只放在顶层，每位发言者只出现一次。逐人核对本轮场景和回复，首次记录已明确的现状，以后只改有依据的字段。
格式 {"target":"角色:姓名","path":"/字段名","op":"set","value":"新值","evidence":"本轮原文"}。证据逐字引自本轮场景或本人回复，不能用玩家对白、假设或计划。
文字字段 /位置、/穿着、/身体状况、/情绪、/正在做的事，列表字段 /随身物品、/饮食记录。饮食只追加实际吃喝的品名，其余写完整现状。没提到的继续保持，不得混用人物。
"""

// 每个变动回合保存对应角色的完整快照。按会话与角色 ID 回放，撤回后自然回到上一次。
internal fun World.currentState(roleId: String): String =
    if (!memoryEnabled) "{}" else localTurns.asReversed().firstNotNullOfOrNull { it.roleStates[roleId] } ?: "{}"

internal fun World.roleBaseline(cast: List<WorldRole>) =
    StateBaseline(StateSchema.characterDefaults(), cast.map {
        StateOwner(it.id, it.name, StateScope.Role, StateSnapshot(currentState(it.id)))
    })

internal fun World.trackRoles(
    cast: List<WorldRole>, replies: List<WorldReply>, scene: String, changes: List<StateChange>,
): Map<String, String> {
    val frame = roleBaseline(cast)
    val facts = frame.explicitFacts(scene) + replies.flatMap { frame.explicitFacts(it.text, it.roleId, fromReply = true) }
    return buildMap {
        for (owner in frame.owners) {
            val text = replies.firstOrNull { it.roleId == owner.id }?.text.orEmpty()
            val mine = changes.filter { it.target?.replaceFirst("角色：","角色:") == owner.target || (it.target == null && cast.size == 1) }
            val direct = facts.filter { it.target == owner.target }
            if (mine.isEmpty() && direct.isEmpty()) continue
            // 每个人只可用自己的应答和本轮场景作证，其他人错误的状态不能覆盖本人的值。
            val next = frame.turnCommit(mine, direct, text, scene)
            next.writes.singleOrNull()?.let { put(owner.id, it.next) }
        }
    }
}
