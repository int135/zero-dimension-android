package com.example.write.world

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ourworld.feature.ai.CREATIVE_CHARACTER_PROFILE_LIMIT
import com.example.ourworld.feature.ai.CharacterProfileField
import com.example.ourworld.feature.ai.characterProfileLength
import com.example.write.AdaptiveConversationOverlay
import com.example.write.R
import com.example.write.SelectedSurfaceOpacity

private val WorldPanel.label: String get() = when (this) {
    WorldPanel.COPIES -> "选择副本"
    WorldPanel.PLACES -> "选择场景"
    WorldPanel.CHATS -> "选择会话"
    WorldPanel.ACTIONS -> "操作"
    WorldPanel.EDIT_CHAT -> "编辑会话"
    WorldPanel.NEW_PLACE -> "新建场景"
    WorldPanel.NEW_CHAT -> "新建会话"
    WorldPanel.RENAME_CHAT -> "重命名会话"
    WorldPanel.NOTES -> "共同进度"
    WorldPanel.INVITE -> "在场角色"
    WorldPanel.TARGET -> "指定回应"
    WorldPanel.RECALL_LINE -> "从记录中撤回"
    WorldPanel.REWIND -> "撤回此轮"
    WorldPanel.ROLES -> "角色设定"
    WorldPanel.EDIT_ROLE -> "编辑角色"
    WorldPanel.DELETE_ROLE -> "移除角色设定"
    WorldPanel.DELETE_CHAT -> "删除会话"
    WorldPanel.DELETE_PLACE -> "删除场景"
    WorldPanel.INHERITED_MEMORY -> "继承的剧情记忆"
}

@Composable
internal fun BoxScope.WorldOverlay(ui: WorldController, world: World?, scene: World?, chat: World?) {
    var library by remember(world?.id) { mutableStateOf(false) }
    if (library && world != null) {
        com.example.ourworld.feature.ai.CopyStoryLibrary(world.id, scenesFirst = true) { library = false; ui.open() }
        return
    }
    val pane = ui.pane ?: return
    val focus = LocalFocusManager.current
    val saved = rememberSaveableStateHolder()
    val visited = remember { mutableSetOf<String>() }
    val path = generateSequence(pane) { it.parent }.toList().asReversed().map { it.screen.name }
    val pageKey = path.joinToString("/")
    // Keep parent form inputs and scroll while a child is open. Leaving a branch discards that branch.
    SideEffect {
        val families = path.indices.map { i -> path.take(i + 1).joinToString("/") }.toSet()
        (visited - families).forEach { saved.removeState(it); visited.remove(it) }
        visited.add(pageKey)
    }
    fun close(all: Boolean = true) {
        if (ui.busy) return
        focus.clearFocus()
        if (all) ui.open() else ui.backPanel()
    }
    AdaptiveConversationOverlay(
        title = pane.screen.label, dismissEnabled = !ui.busy, onDismiss = { close() }, panelTag = "world.overlay",
    ) {
        saved.SaveableStateProvider(pageKey) {
            when (pane.screen) {
                WorldPanel.COPIES -> WorldPickerList(ui, ::close) {
                    if (ui.book.worlds.isEmpty()) Text("暂无创作副本")
                    ui.book.worlds.forEach { copy ->
                        PanelRow(copy.name, ui, selected = copy.id == ui.address.copy) { ui.select(copy.id) }
                    }
                }
                WorldPanel.PLACES -> if (world != null) WorldPickerList(ui, ::close) {
                    PanelRow("＋ 新建场景", ui, tag = "world.new-place") { ui.advancePanel(WorldPanel.NEW_PLACE) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    if (world.places.isEmpty()) Text("暂无场景，可新建一个地点开始创作。", style = MaterialTheme.typography.bodyMedium)
                    world.places.forEach { place ->
                        PickerEntry(place, ui, selected = place == ui.address.place,
                            icon = R.drawable.ic_ai_delete, action = "删除场景：$place",
                            showAction = true, onAction = { ui.choosePlaceDeletion(world, place) },
                            onSelect = { ui.enter(world, place) })
                    }
                }
                WorldPanel.CHATS -> if (scene != null) WorldPickerList(ui, ::close) {
                    PanelRow("＋ 新建会话", ui, tag = "world.new-chat") { ui.advancePanel(WorldPanel.NEW_CHAT) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    scene.conversations.filter { it.place == scene.place }.forEach { session ->
                        PickerEntry(session.name, ui, selected = session.id == ui.address.chat,
                            icon = R.drawable.ic_ai_edit, action = "编辑会话：${session.name}",
                            onAction = { ui.editConversation(scene, session) },
                            onSelect = { ui.conversation(scene, session.id) })
                    }
                }
                WorldPanel.ACTIONS -> if (world != null) WorldPickerList(ui, ::close) {
                    if (chat != null) {
                        if (chat.present.isNotEmpty() && chat.localTurns.isNotEmpty()) PanelRow("续写", ui) {
                            ui.open(); ui.continueConversation(chat)
                        }
                        if (chat.present.isNotEmpty()) PanelRow("指定回应", ui) { ui.advancePanel(WorldPanel.TARGET) }
                        // 查看当前会话继承的同副本剧情，返回时还在操作菜单。
                        PanelRow("继承剧情", ui, tag = "world.memory") { ui.advancePanel(WorldPanel.INHERITED_MEMORY) }
                    }
                    PanelRow("共同进度", ui) { ui.advancePanel(WorldPanel.NOTES) }
                    PanelRow("剧情概要", ui, tag = "world.story", icon = R.drawable.ic_plot_summary) {
                        library = true
                    }
                }
                WorldPanel.EDIT_CHAT -> pane.target?.conversation?.let { conversation ->
                    WorldPickerList(ui, ::close) {
                        Text(conversation.name, style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        PanelRow("重命名会话", ui) { ui.advancePanel(WorldPanel.RENAME_CHAT) }
                        PanelRow("删除会话", ui, destructive = true) { ui.advancePanel(WorldPanel.DELETE_CHAT) }
                    }
                }
                WorldPanel.NEW_PLACE -> if (world != null) NameAndCast(world, ui, scene = true, onNav = ::close)
                WorldPanel.NEW_CHAT -> if (scene != null) NameAndCast(scene, ui, scene = false, onNav = ::close)
                WorldPanel.RENAME_CHAT -> pane.target?.conversation?.let { conversation ->
                    var name by rememberSaveable(conversation.id) { mutableStateOf(conversation.name) }
                    WorldPanelForm(ui, ::close, "保存", { ui.renameConversation(name.trim()) },
                        valid = name.isNotBlank()) {
                        NameField(name, "会话名称", ui.busy) { if (it.length <= 40) name = it }
                    }
                }
                WorldPanel.NOTES -> if (world != null) ProgressPanel(world, ui, ::close)
                WorldPanel.INVITE -> if (chat != null) InvitePanel(chat, ui, ::close)
                WorldPanel.TARGET -> if (chat != null) TargetPanel(chat, ui, ::close)
                WorldPanel.RECALL_LINE -> ui.recallTarget?.let { (snapshot, line) ->
                    val turn = snapshot.localTurns.single { it.tick == line.tick && it.id == line.turnId }
                    val reply = turn.replies.singleOrNull { it.roleId == line.roleId }
                    WorldPanelForm(ui, ::close, "确认撤回", ui::recallLine, destructive = true) {
                        val message = if (line.roleId == null) {
                            if (turn.replies.isEmpty()) "将从数据库删除你的这条消息。"
                            else "将从数据库删除你的这条消息，以及本轮的 ${turn.replies.size} 条角色回复。"
                        } else "将从数据库删除「${reply?.name}」的这条回复。"
                        Text(message)
                        Text((reply?.text ?: turn.userText).excerpt(100), style = MaterialTheme.typography.bodyMedium)
                        Text("其他发言和已成章正文保留。受影响的概要会失效，本会话从这轮起的角色状态回到此前记录；不会向角色发送通知。")
                    }
                }
                WorldPanel.REWIND -> if (chat != null) ui.rewindChoice?.let { RewindPanel(chat, it, ui, ::close) }
                WorldPanel.ROLES -> if (world != null) WorldPickerList(ui, ::close) {
                    PanelRow("＋ 添加角色", ui) { ui.editRole(null) }
                    world.roles.forEach { role -> PanelRow(role.name, ui) { ui.editRole(role) } }
                }
                WorldPanel.EDIT_ROLE -> if (world != null) EditRolePanel(world, ui, ::close)
                WorldPanel.INHERITED_MEMORY -> if (chat != null) InheritedMemoryPanel(chat, ui, ::close)
                WorldPanel.DELETE_CHAT -> pane.target?.let { target ->
                    target.conversation?.let { session ->
                        WorldPanelForm(ui, ::close, "确认删除", ui::deleteConversation, destructive = true) {
                            val turns = target.world.turns.count { it.place == target.place && it.conversationId == session.id }
                            Text("将永久删除「${target.place}」中的会话「${session.name}」、其中的 $turns 轮对话和未发送草稿。已采纳的小说章节保留。")
                        }
                    }
                }
                WorldPanel.DELETE_PLACE -> pane.target?.let { target ->
                    WorldPanelForm(ui, ::close, "确认删除", ui::deletePlace, destructive = true) {
                        val sessions = target.world.conversations.count { it.place == target.place }
                        val turns = target.world.turns.count { it.place == target.place }
                        Text("将永久删除场景「${target.place}」、其中的 $sessions 个会话、$turns 轮对话和未发送草稿。已采纳的小说章节保留。")
                    }
                }
                WorldPanel.DELETE_ROLE -> if (world != null) ui.editedRole?.let { role ->
                    WorldPanelForm(ui, ::close, "确认移除", { ui.deleteRole(world, role) }) {
                        Text("从副本移除「${role.name}」的角色设定。")
                    }
                }
            }
        }
    }
}

// The selection target and the management target are siblings (including in accessibility).
@Composable
private fun PickerEntry(label: String, ui: WorldController, selected: Boolean, icon: Int, action: String,
    showAction: Boolean = true, onAction: () -> Unit, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().clipPanelRow(selected), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = !ui.busy, role = Role.Button, onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        }
        if (showAction) IconButton(onClick = onAction, enabled = !ui.busy, modifier = Modifier.size(48.dp)) {
            Icon(painterResource(icon), contentDescription = action, modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PanelRow(label: String, ui: WorldController, tag: String? = null, selected: Boolean = false, icon: Int? = null,
    destructive: Boolean = false, onClick: () -> Unit) {
    val tagged = if (tag == null) Modifier else Modifier.testTag(tag)
    Row(tagged.fillMaxWidth().heightIn(min = 48.dp).clipPanelRow(selected)
        .selectable(selected = selected, enabled = !ui.busy, role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(painterResource(icon), null, Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
        }
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            color = when {
                destructive -> MaterialTheme.colorScheme.error
                selected -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurface
            })
    }
}

@Composable
private fun Modifier.clipPanelRow(selected: Boolean) =
    if (selected) background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = SelectedSurfaceOpacity), RoundedCornerShape(10.dp)) else this

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InheritedMemoryPanel(world: World, ui: WorldController, onNav: (Boolean) -> Unit) {
    val participants = world.present
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val actor = participants.firstOrNull { it.id == picked } ?: participants.firstOrNull()
    WorldPanelForm(ui, onNav) {
        if (actor == null) {
            Text("当前会话没有在场角色。")
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                participants.forEach { participant ->
                    FilterChip(selected = actor.id == participant.id, onClick = { picked = participant.id },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = SelectedSurfaceOpacity),
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ), label = { Text(participant.name, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                }
            }
            Text("主线和场景共用此副本的全文概要；背景不等于角色亲历。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val inherited = world.inheritedOverviewForPrompt()
            if (inherited.isBlank()) Text("暂无全文概要")
            else SelectionContainer { Text(inherited, modifier = Modifier.testTag("world.inherited-overview")) }
        }
    }
}

@Composable
private fun WorldPickerList(ui: WorldController, onNav: (Boolean) -> Unit, content: @Composable ColumnScope.() -> Unit) =
    WorldPanelForm(ui, onNav, body = content)

@Composable
private fun WorldPanelForm(
    ui: WorldController,
    onNav: (Boolean) -> Unit,
    confirm: String? = null,
    onConfirm: () -> Unit = {},
    valid: Boolean = true,
    destructive: Boolean = false,
    alternative: (@Composable RowScope.() -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    val pane = ui.pane ?: return
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (pane.parent != null) WorldIcon(R.drawable.ic_world_back, "返回面板", !ui.busy) { onNav(false) }
            Text(pane.screen.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            WorldIcon(R.drawable.ic_home_close, "关闭面板", !ui.busy) { onNav(true) }
        }
        if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            body()
        }
        if (confirm != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically) {
                alternative?.invoke(this)
                Button(onClick = { focus.clearFocus(); onConfirm() }, enabled = !ui.busy && valid,
                    modifier = Modifier.testTag("world.confirm"),
                    colors = if (destructive) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        else ButtonDefaults.buttonColors()) { Text(confirm) }
            }
        }
    }
}

@Composable
private fun NameField(value: String, label: String, busy: Boolean, change: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = change, label = { Text(label) }, singleLine = true,
        enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("world.name"))
}

@Composable
private fun NameAndCast(world: World, ui: WorldController, scene: Boolean, onNav: (Boolean) -> Unit) {
    var name by rememberSaveable { mutableStateOf(if (scene) "" else nextConversationName(world)) }
    val roster = world.roles.map { it.id }.toSet()
    var chosen by rememberSaveable {
        mutableStateOf(ArrayList(if (scene) emptyList() else (world.casts[world.place] ?: world.present.map { it.id })))
    }
    val validRoles = chosen.filter { it in roster }
    val typed = name.trim()
    val duplicate = if (scene) world.places.any { it.equals(typed, ignoreCase = true) }
        else world.conversations.any { it.place == world.place && it.name.equals(typed, ignoreCase = true) }
    WorldPanelForm(ui, onNav, "创建", {
        if (scene) ui.createPlace(world, typed, validRoles) else ui.createConversation(world, typed, validRoles)
    }, valid = typed.isNotEmpty() && !duplicate) {
        NameField(name, if (scene) "场景名称" else "会话名称", ui.busy) {
            if (it.length <= (if (scene) 20 else 40)) name = it
        }
        if (duplicate) Text("名称已存在", color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall)
        Text(if (scene) "默认角色" else "在场角色", style = MaterialTheme.typography.labelLarge)
        CastRows(world, validRoles.toSet(), ui) { chosen = ArrayList(it) }
    }
}

internal fun nextConversationName(world: World): String {
    val titles = world.conversations.filter { it.place == world.place }.map { it.name }.toHashSet()
    return generateSequence(1) { it + 1 }.map { "会话 $it" }.first { it !in titles }
}

@Composable
private fun InvitePanel(world: World, ui: WorldController, onNav: (Boolean) -> Unit) {
    val present = world.present.map { it.id }
    val roleIds = world.roles.map { it.id }
    var chosen by rememberSaveable(world.id, world.place, world.activeConversationId, present, roleIds) {
        mutableStateOf(ArrayList(present))
    }
    val selected = chosen.toSet()
    WorldPanelForm(ui, onNav, "保存", { ui.setCast(world, chosen.toList()) }, valid = selected != present.toSet()) {
        if (world.roles.isEmpty()) {
            Text("这个副本还没有角色。")
        } else {
            // Stage changes locally. Dismissing without saving does not alter membership.
            listOf(true, false).forEach { inside ->
                val group = world.roles.filter { (it.id in selected) == inside }
                Text(if (inside) "在场 · ${group.size}" else "可邀请 · ${group.size}",
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (group.isEmpty()) Text(if (inside) "还没有角色在场" else "角色都已在场",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                group.forEach { actor ->
                    val action = if (inside) "离开" else "邀请"
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("world.cast." + actor.id)
                        .selectable(selected = inside, enabled = !ui.busy, role = Role.Button) {
                            chosen = ArrayList(if (inside) chosen - actor.id else chosen + actor.id)
                        }.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(actor.name, Modifier.weight(1f))
                        Text(action, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        if (ui.canEditRoles) TextButton(onClick = { ui.advancePanel(WorldPanel.ROLES) }, enabled = !ui.busy) {
            Text(if (world.roles.isEmpty()) "打开角色设定" else "角色设定")
        }
    }
}

@Composable
private fun CastRows(world: World, chosen: Set<String>, ui: WorldController, pick: (Set<String>) -> Unit) {
    if (world.roles.isEmpty()) {
        if (ui.canEditRoles) TextButton(onClick = { ui.advancePanel(WorldPanel.ROLES) }, enabled = !ui.busy) {
            Text("打开角色设定")
        } else Text("还没有角色")
    }
    world.roles.forEach { actor ->
        val selected = actor.id in chosen
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = selected, enabled = !ui.busy, role = Role.Checkbox) {
                pick(if (it) chosen + actor.id else chosen - actor.id)
            }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Checkbox(checked = selected, onCheckedChange = null)
            Text(actor.name, Modifier.weight(1f))
        }
    }
}

@Composable
private fun EditRolePanel(world: World, ui: WorldController, onNav: (Boolean) -> Unit) {
    val role = ui.editedRole
    var name by rememberSaveable(role?.id) { mutableStateOf(role?.name.orEmpty()) }
    var persona by rememberSaveable(role?.id) { mutableStateOf(role?.persona.orEmpty()) }
    val profileLength = remember(persona) { characterProfileLength(persona) }
    WorldPanelForm(ui, onNav, "保存", { ui.saveRole(world, name, persona) },
        valid = name.isNotBlank() && profileLength <= CREATIVE_CHARACTER_PROFILE_LIMIT,
        alternative = if (role == null) null else {
            { TextButton(enabled = !ui.busy, onClick = { ui.advancePanel(WorldPanel.DELETE_ROLE) }) { Text("移除角色") } }
        }) {
        NameField(name, "角色名称", ui.busy) { if (it.length <= 100) name = it }
        CharacterProfileField(persona, { persona = it }, profileLength, "身份、性格或关系", !ui.busy, 3)
    }
}

@Composable
private fun TargetPanel(world: World, ui: WorldController, onNav: (Boolean) -> Unit) {
    val draft = ui.drafts[world]
    var selected by rememberSaveable { mutableStateOf(draft.targetId) }
    WorldPanelForm(ui, onNav, "确定", {
        ui.drafts[world] = draft.copy(targetId = selected)
        ui.open()
    }) {
        Column(Modifier.selectableGroup()) {
            (listOf<Pair<String?, String>>(null to "不指定") + world.present.map { it.id to it.name }).forEach { (id, label) ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                    selected = selected == id, role = Role.RadioButton, onClick = { selected = id },
                ), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected == id, onClick = null)
                    Text(label, Modifier.padding(start = 12.dp))
                }
            }
        }
    }
}

@Composable
private fun ProgressPanel(world: World, ui: WorldController, onNav: (Boolean) -> Unit) {
    var notes by rememberSaveable { mutableStateOf(progressDraft(world.notes, ui.quotedProgress)) }
    var goal by rememberSaveable { mutableStateOf(world.goal) }
    WorldPanelForm(ui, onNav, "保存", { ui.notes(world, goal, notes) }, valid = notes.length <= 800) {
        OutlinedTextField(value = goal, onValueChange = { if (it.length <= 500) goal = it },
            label = { Text("共同目标") }, enabled = !ui.busy, maxLines = 3,
            modifier = Modifier.fillMaxWidth().testTag("world.goal"))
        OutlinedTextField(value = notes, onValueChange = { if (it.length <= maxOf(800, notes.length)) notes = it },
            isError = notes.length > 800, label = { Text("共享笔记") }, enabled = !ui.busy,
            minLines = 3, maxLines = 7, modifier = Modifier.fillMaxWidth().testTag("world.notes"),
            supportingText = if (notes.length <= 800) null else { { Text("还需精简 ${notes.length - 800} 字") } })
    }
}

@Composable
private fun RewindPanel(world: World, turn: WorldTurn, ui: WorldController, onNav: (Boolean) -> Unit) {
    val existingDraft = ui.drafts[world]
    WorldPanelForm(ui, onNav, "撤回", { ui.rewind(world, turn) }) {
        Text("撤回这一轮及本会话之后的消息。其他会话和共同进度不变。")
        if (turn.userText.isNotBlank()) {
            Text(if (existingDraft.text.isBlank() && existingDraft.scene.isBlank()) "原输入会填回输入框。"
            else "原输入会替换输入框里的草稿。")
        }
    }
}

@Composable
internal fun WorldProblem(message: String, onDismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(message, Modifier.weight(1f).heightIn(max = 72.dp).verticalScroll(rememberScrollState())
            .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        IconButton(onClick = onDismiss) { Icon(painterResource(R.drawable.ic_home_close), "关闭提示") }
    }
}

