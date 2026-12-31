package com.example.write.world

import androidx.activity.compose.BackHandler
import com.example.ourworld.feature.ai.CreativeStateSchemaDialog
import com.example.ourworld.feature.ai.state.stateValue
import com.example.ourworld.feature.ai.state.toEditorText
import androidx.compose.foundation.layout.*

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ourworld.core.data.LocalModelClient
import com.example.ourworld.feature.ai.CreativeRepository
import com.example.ourworld.feature.ai.CreativeStore
import com.example.ourworld.feature.ai.AiLayout
import com.example.ourworld.feature.ai.AiMessage
import com.example.ourworld.feature.ai.ChatMessage
import com.example.write.LocalWriteDrawerIsOpen
import com.example.write.OpenMenuButton
import com.example.write.keepContentDrag
import com.example.ourworld.feature.ai.PlotReference
import com.example.ourworld.feature.ai.PlotReferenceDialog
import com.example.write.R
import com.example.write.ChatInputField

import com.example.write.ComposerModeSwitch
import com.example.write.novel.NovelCutoff
import com.example.write.novel.NovelSource

@Composable
internal fun WorldScreen(drafts: WorldDrafts, onOpenMenu: () -> Unit,
    onNovel: (NovelCutoff) -> Unit = {}) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val ui = remember(app, scope) {
        val roleEditor = object : WorldRoleEditor {
            private suspend fun repository(world: World): CreativeRepository {
                val store = CreativeStore.get(app)
                val copy = store.copies().first { it.id == world.id }
                return CreativeRepository(store, LocalModelClient(app), copy)
            }
            override suspend fun save(world: World, role: WorldRole?, name: String, persona: String) {
                repository(world).saveCharacter(role?.id, name, persona)
            }
            override suspend fun delete(world: World, role: WorldRole) {
                repository(world).deleteCharacter(role.id)
            }
        }
        WorldController(scope, drafts, WorldRepository(app), WorldResume.onDevice(app), roleEditor)
    }
    LaunchedEffect(ui) { ui.load() }
    val store=remember(app){ CreativeStore.get(app) }
    val revision by store.plotSync.changes.collectAsState()
    val overviewReset by store.overviewChanges.collectAsState()
    var seenOverviewReset by remember(ui){mutableStateOf(overviewReset)}
    val copy=ui.address.copy
    LaunchedEffect(revision,overviewReset,copy,ui.busy,ui.pane) {
        if(copy!=null && !ui.busy && ui.book.active?.id==copy) {
            val text=if(store.autoOverview(copy)) store.plotText(copy) else ""
            ui.refreshSynopsis(copy,text)
            if(seenOverviewReset!=overviewReset) {
                ui.refreshPlotReferences(copy,WorldDatabase(store).read().worlds.firstOrNull{it.id==copy})
                seenOverviewReset=overviewReset
            }
        }
    }
    WorldContent(ui, onOpenMenu, onNovel = onNovel)
}

@Composable
internal fun WorldContent(ui: WorldController, onOpenMenu: () -> Unit, onNovel: (NovelCutoff) -> Unit = {}) {
    val world = ui.book.active?.takeIf { it.id == ui.address.copy }
    val scene = world?.takeIf { it.place == ui.address.place }
    val chat = scene?.takeIf { ui.address.chat != null && it.activeConversationId == ui.address.chat }
    com.example.write.SaveBeforeDrawerNavigation { next -> if (!ui.selectingCopy) next() }
    val showingPanel = ui.pane != null
    val focus = LocalFocusManager.current
    BackHandler(enabled = !LocalWriteDrawerIsOpen.current && (showingPanel || ui.busy)) {
        if (showingPanel) {
            if (!ui.busy) { focus.clearFocus(); ui.backPanel() }
        } else if (ui.sending) ui.stop()
    }
    LaunchedEffect(ui.panel) { if (showingPanel) focus.clearFocus() }
    Box(Modifier.fillMaxSize().then(if (showingPanel || ui.busy) Modifier.keepContentDrag() else Modifier).imePadding().testTag("world.screen")) {
        // Do not replace, resize or remount the conversation when a picker/form opens.
        AiLayout(if (showingPanel) Modifier.semantics { hideFromAccessibility() } else Modifier) {
            WorldHeader(ui, world, onOpenMenu)
            if (ui.busy && !ui.sending && !showingPanel) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (ui.error != null && !showingPanel) {
                WorldProblem(ui.error.orEmpty(), onDismiss = { ui.open() })
                if (ui.book.worlds.isEmpty()) TextButton(onClick = ui::load) { Text("重试") }
            }
            key(chat?.id, chat?.activeConversationId) {
                if (chat != null) {
                    WorldHistory(chat, ui, Modifier.weight(1f)) { id ->
                        onNovel(NovelCutoff(chat.id, NovelSource.SCENE, id))
                    }
                } else {
                    Box(Modifier.fillMaxWidth().weight(1f).testTag("world.empty-history"), contentAlignment = Alignment.Center) {
                        if (world != null && world.places.isEmpty()) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("暂无场景", style = MaterialTheme.typography.titleMedium)
                                Text("主线正文在创作板块，这里可以新建独立场景。", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                TextButton(onClick = { ui.open(WorldPanel.NEW_PLACE) }, enabled = !ui.busy && !showingPanel,
                                    modifier = Modifier.testTag("world.new-place-empty")) { Text("新建场景") }
                            }
                        }
                    }
                }
            }
            WorldComposer(world, scene, chat, ui, when {
                world == null && ui.book.worlds.isEmpty() && !ui.busy -> "先在主线中建立副本"
                world == null -> "请先选择副本"
                scene == null -> "选择或新建场景"
                chat == null -> "选择或新建会话"
                chat.present.isEmpty() -> "先邀请角色"
                else -> null
            })
        }
        if (showingPanel) {
            // Parent/child panes remember forms locally, but those drafts never enter Activity saved state.
            CompositionLocalProvider(LocalSaveableStateRegistry provides null) { WorldOverlay(ui, world, scene, chat) }
        }
    }
}

@Composable
private fun WorldHeader(ui: WorldController, world: World?, onOpenMenu: () -> Unit) {
    val focus = LocalFocusManager.current
    fun show(which: WorldPanel) { focus.clearFocus(); ui.open(which) }
    val enabled = !ui.busy && ui.panel == null
    val nav = com.example.write.LocalCreativeNav.current
    if (nav != null) {
        com.example.write.CreativeTabs(nav, enabled = enabled) {
            com.example.write.CompactCopyButton(world?.name, "world.pick-copy", enabled) { show(WorldPanel.COPIES) }
        }
        return
    }
    Row(Modifier.fillMaxWidth().testTag("world.copy-row"), verticalAlignment = Alignment.CenterVertically) {
        if (ui.panel == null) OpenMenuButton(onOpenMenu)
        else WorldIcon(R.drawable.ic_home_menu, "打开菜单", false, onOpenMenu)
        WorldPicker("副本", world?.name, Modifier.weight(1f), "world.pick-copy", enabled) { show(WorldPanel.COPIES) }
    }
}

@Composable
private fun WorldPicker(kind: String, selection: String?, modifier: Modifier, tag: String, enabled: Boolean,
    onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    TextButton(onClick = onOpen, enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = if (selection != null) colors.primary else colors.onSurfaceVariant),
        modifier = modifier.heightIn(min = 48.dp).testTag(tag).semantics {
            contentDescription = if (selection == null) "选择$kind" else "$kind：$selection"
        }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(if (selection == null) "选择$kind" else "$kind · $selection", Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(painterResource(R.drawable.ic_home_drawer_chevron), null, Modifier.size(14.dp))
        }
    }
}

@Composable
internal fun WorldIcon(icon: Int, description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) { Icon(painterResource(icon), description) }
}

@Composable
private fun WorldHistory(world: World, ui: WorldController, modifier: Modifier, onNovel: (String) -> Unit) {
    val turns = remember(world) { world.localTurns }
    val canInteract = !ui.busy && ui.panel == null
    val restored = remember { ui.drafts.viewport(world) }
    val first = restored?.first?.coerceIn(0, turns.lastIndex.coerceAtLeast(0)) ?: 0
    val scroll = rememberLazyListState(first, restored?.second?.takeIf { restored.first == first } ?: 0)
    val focus = LocalFocusManager.current
    var alreadyOpened by remember { mutableStateOf(false) }
    LaunchedEffect(turns.lastOrNull()?.id, ui.sending) {
        val needLatest = alreadyOpened || restored == null || ui.sending
        alreadyOpened = true
        val index = if (ui.sending) turns.size else turns.lastIndex
        if (needLatest && index >= 0) scroll.scrollToItem(index)
    }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.firstVisibleItemIndex to scroll.firstVisibleItemScrollOffset }.collect { (index, offset) ->
            if (ui.address.copy == world.id && ui.address.chat == world.activeConversationId) {
                ui.drafts.viewport(world, index, offset)
            }
        }
    }
    LazyColumn(modifier.fillMaxWidth().testTag("world.history"), state = scroll,
        verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
        items(turns, key = { it.id }) { turn ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!turn.isContinuation) ChatMessage(AiMessage("user", turn.userText), interactive = canInteract,
                    draftLabel = "片段记入共同进度",
                    onDraft = if (!canInteract) null else { { excerpt -> ui.quote(turn.place, "我", excerpt) } },
                    rollbackLabel = "撤回并编辑", rollbackEnabled = canInteract,
                    onRollback = { ui.chooseRewind(turn) },
                    onRecall = if (!canInteract) null else { { ui.chooseRecall(world, turn, null) } },
                    onNovel = if (!canInteract) null else { { focus.clearFocus(); onNovel(turn.id + ":0") } })
                turn.replies.forEachIndexed { index, reply ->
                    Text(reply.name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary)
                    ChatMessage(AiMessage("assistant", reply.text), interactive = canInteract,
                        draftLabel = "片段记入共同进度",
                        onDraft = if (!canInteract) null else { { excerpt -> ui.quote(turn.place, reply.name, excerpt) } },
                        rollbackLabel = if (turn.isContinuation) "撤回续写" else "撤回并编辑",
                        rollbackEnabled = canInteract, onRollback = { ui.chooseRewind(turn) },
                        onRecall = if (!canInteract) null else { { ui.chooseRecall(world, turn, reply.roleId) } },
                        onNovel = if (!canInteract) null else { { focus.clearFocus(); onNovel(turn.id + ":" + (reply.materialPart ?: (index + 1))) } })
                }
            }
        }
        if (ui.sending) item("pending") {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!ui.continuing) ChatMessage(AiMessage("user", ui.drafts[world].message()))
                Text("正在回应…", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun WorldComposer(copy: World?, scene: World?, world: World?, ui: WorldController, lockedReason: String?) {
    val draft = world?.let { ui.drafts[it] } ?: WorldDraft()
    val focus = LocalFocusManager.current
    val target = world?.present?.firstOrNull { it.id == draft.targetId }
    val enabled = !ui.busy && ui.panel == null
    val editable = enabled && lockedReason == null
    var showPlot by remember(world?.id,world?.activeConversationId){mutableStateOf(false)}
    if(showPlot) {
        val snapshot=world?.localTurns?.lastOrNull()?.let { turn ->
            turn.plotReference?.let { PlotReference("同副本全文概要",it,session=turn.sessionReference) } ?: PlotReference(recorded=false)
        }
        PlotReferenceDialog(snapshot){showPlot=false}
    }
    fun show(panel: WorldPanel) { focus.clearFocus(); ui.open(panel) }
    fun update(next: WorldDraft) {
        if (world != null) ui.drafts[world] = next
    }
    // Share the old creative page's existing AiLayout margins; do not inset the composer again.
    Column(Modifier.fillMaxWidth().keepContentDrag().testTag("world.composer"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // 继承剧情移入操作菜单，剩下六个按钮各保留 48dp 的点击区域。
            val toolsWidth = 48.dp * 6
            val sizing = if (maxWidth < toolsWidth) Modifier.horizontalScroll(rememberScrollState()).width(toolsWidth)
                else Modifier.fillMaxWidth()
            Row(sizing.testTag("world.composer-tools"), verticalAlignment = Alignment.CenterVertically) {
                WorldComposerTool(R.drawable.ic_world_scene, scene?.let { "场景：${it.place}" } ?: "选择场景",
                    enabled && copy != null, "world.pick-place", selected = scene != null) { show(WorldPanel.PLACES) }
                WorldComposerTool(R.drawable.ic_world_conversation,
                    world?.activeConversation?.let { "会话：${it.name}" } ?: "选择会话",
                    enabled && scene != null, "world.pick-chat", selected = world != null) { show(WorldPanel.CHATS) }

                WorldComposerTool(R.drawable.ic_world_invite, "邀请角色或让角色离开", enabled && world != null,
                    "world.invite") { show(WorldPanel.INVITE) }
                key(world?.id, world?.activeConversationId) {
                    var inspect by remember { mutableStateOf(false) }
                    val staged by ui.pendingStates.collectAsState()
                    val pending = staged?.takeIf { ui.sending && world?.memoryEnabled == true &&
                        it.copy == world.id && it.session == world.activeConversationId }
                    com.example.write.RoleMemoryTool(world?.memoryEnabled, (enabled && world != null) || pending != null,
                        "world.role-memory", "场景当前会话", onInspect = { inspect = true }, inspectOnly = pending != null) {
                        if (world != null) ui.toggleMemory(world)
                    }
                    if (inspect && world != null) WorldMemoryDetails(world, ui, pending?.values) { inspect = false }
                }
                WorldComposerTool(R.drawable.ic_world_more, "操作", enabled && copy != null,
                    "world.more") { show(WorldPanel.ACTIONS) }
                Spacer(Modifier.weight(1f))
                WorldComposerTool(R.drawable.ic_plot_quote,"参考概要",enabled && world!=null,
                    "world.plot-reference"){focus.clearFocus();showPlot=true}
            }
        }
        key(world?.id, world?.activeConversationId) {
            val label = if (draft.sceneMode) "场景与动作" else "我说"
            ChatInputField(
                value = if (ui.sending) "" else if (draft.sceneMode) draft.scene else draft.text,
                sceneMode = draft.sceneMode, editable = editable, generating = ui.sending,
                label = lockedReason ?: if (target != null) "$label · @${target.name}" else label,
                fieldTag = if (draft.sceneMode) "world.scene-draft" else "world.draft",
                actionTag = if (ui.sending) "world.stop" else "world.send",
                canSend = draft.hasText,
                onChange = { update(if (draft.sceneMode) draft.copy(scene = it) else draft.copy(text = it)) },
                onSend = { focus.clearFocus(); if (world != null) ui.send(world) },
                onStop = ui::stop,
                modeSwitch = ComposerModeSwitch(enabled && world != null,
                    if (draft.sceneMode) draft.text.isNotBlank() else draft.scene.isNotBlank(), "world.split") {
                    if (world != null) ui.drafts[world] = draft.copy(sceneMode = !draft.sceneMode)
                },
                extraAction = {
                    if (target != null) WorldIcon(R.drawable.ic_home_close, "取消指定回应", enabled) {
                        ui.drafts[world] = draft.copy(targetId = null)
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorldComposerTool(icon: Int, label: String, enabled: Boolean, tag: String,
    selected: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = onClick, enabled = enabled,
            modifier = Modifier.size(48.dp).testTag(tag)) {
            Icon(painterResource(icon), label, modifier = Modifier.size(24.dp),
                tint = if (enabled && selected) colors.primary else LocalContentColor.current)
        }
    }
}


// 仅展示当前会话在场角色的已验证快照。
@Composable
private fun WorldMemoryDetails(world: World, ui: WorldController, pending: Map<String, String>?, close: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    val schema = remember(world) { world.roleSchema }
    if (editing) {
        CreativeStateSchemaDialog(schema, ui.busy, ui.error, onClose = { editing = false },
            onSave = { ui.saveRoleFields(world, it) { editing = false } }, rolesOnly = true)
        return
    }
    AlertDialog(onDismissRequest = close, title = { Text("当前会话角色状态") }, text = {
        LazyColumn(Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (pending != null) item { Text("正文生成中。本轮状态已写入，若正文中断将恢复上一轮。") }
            if (world.present.isEmpty()) item { Text("请先邀请角色。") }
            items(world.present, key = { it.id }) { role ->
                val state = org.json.JSONObject(pending?.get(role.id) ?: world.currentState(role.id))
                Column {
                    Text(role.name, style = MaterialTheme.typography.titleSmall)
                    if (schema.fields.isEmpty()) Text("尚未设置状态字段")
                    else if (state.length() == 0) Text("等待剧情更新")
                    for (field in schema.fields) state.stateValue(field.path)?.let { value ->
                        Text(field.path.removePrefix("/") + " · " + value.toEditorText().replace("\n", "、"))
                    }
                }
            }
        }
    }, dismissButton = {
        TextButton(enabled = !ui.busy, onClick = { editing = true }) { Text("状态字段") }
    }, confirmButton = { TextButton(onClick = close) { Text("返回") } })
}
