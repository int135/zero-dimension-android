package com.example.write.contacts

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ourworld.feature.ai.AiLayout
import com.example.write.*
import com.example.write.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface Directory<out T> {
    data object Loading : Directory<Nothing>
    data object Failure : Directory<Nothing>
    data class Found<T>(val rows: List<T>) : Directory<T>
}

@Composable
private fun <T> directory(id: Any?, refresh: Int, load: suspend () -> List<T>): Directory<T> {
    var value by remember(id, refresh) { mutableStateOf<Directory<T>>(Directory.Loading) }
    LaunchedEffect(id, refresh) {
        try { value = Directory.Found(load()) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { value = Directory.Failure }
    }
    return value
}

@Composable
internal fun ContactScreen(mailbox: ContactMailbox) = ContactContent(mailbox.port, mailbox::thread)

@Composable
internal fun ContactContent(port: InboxPort, getThread: (Peer) -> PrivateThread) {
    // Save only the peer's origin with its id. Never restore an obsolete global copy from this tab.
    var peerCopy by rememberSaveable { mutableStateOf<String?>(null) }
    var roleId by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var changing by remember { mutableStateOf(false) }
    var pickError by remember { mutableStateOf(false) }
    SaveBeforeDrawerNavigation { next -> if (!changing) next() }
    var picking by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val copies = directory(port, refresh) { port.copies() }
    val copy = (copies as? Directory.Found)?.rows?.firstOrNull { it.selected }
    val copyId = copy?.id
    var showStory by remember(copyId) { mutableStateOf(false) }
    if (showStory && copyId != null) {
        com.example.ourworld.feature.ai.CopyStoryLibrary(copyId) { showStory = false }
    }
    val roles = copy?.let { directory(it.id, refresh) { port.roles(it.id) } }
    val role = (roles as? Directory.Found)?.rows?.firstOrNull { peerCopy == copyId && it.id == roleId }
    val focus = LocalFocusManager.current
    // A deleted copy/role should never silently open someone with the same display name.
    LaunchedEffect(copies, copyId) {
        if (copies is Directory.Found && peerCopy != copyId) { peerCopy = null; roleId = null }
    }
    LaunchedEffect(roles, roleId) {
        if (roles is Directory.Found && roleId != null && role == null) roleId = null
    }
    BackHandler(!LocalWriteDrawerIsOpen.current && (picking || roleId != null)) {
        focus.clearFocus()
        if (!changing) { if (picking) picking = false else roleId = null }
    }
    val nav = LocalCreativeNav.current
    val colors = MaterialTheme.colorScheme
    val tools: @Composable () -> Unit = {
        if (copy != null) Box {
            var expanded by remember(copyId, roleId) { mutableStateOf(false) }
            IconButton(onClick = { focus.clearFocus(); expanded = true }, modifier = Modifier.testTag("contacts.more")) {
                Icon(painterResource(R.drawable.ic_world_more), "更多聊天工具")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                com.example.ourworld.feature.ai.CreativeMenuItem("剧情概要", R.drawable.ic_plot_summary, "contacts.story") {
                    expanded = false
                    showStory = true
                }
            }
        }
    }
    Box(Modifier.fillMaxSize().imePadding().then(if (picking) Modifier.keepContentDrag() else Modifier).testTag("contacts.screen")) {
        AiLayout(if (picking) Modifier.semantics { hideFromAccessibility() } else Modifier) {
            if (nav != null) CreativeTabs(nav, enabled = !picking) {
                if (copy != null) CompactCopyButton(copy.name, "contacts.change-copy", true) {
                    focus.clearFocus(); picking = true
                } else Spacer(Modifier.width(48.dp))
            }
            if (copy != null && role != null) {
                key(copy.id, role.id) {
                    val state = remember(port) { getThread(Peer(copy.id, role.id)) }
                    LaunchedEffect(state) { state.open() }
                    var historyOpen by remember { mutableStateOf(false) }
                    var pendingDelete by remember { mutableStateOf<Set<String>?>(null) }
                    val canDelete = state.ready && !state.loading && !state.sending && !state.deleting
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { focus.clearFocus(); roleId = null }, modifier = Modifier.testTag("contacts.back")) {
                            Icon(painterResource(R.drawable.ic_world_back), "返回通讯录", Modifier.size(20.dp))
                        }
                        Text(role.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton(enabled = state.ready && !state.loading, onClick = {
                            focus.clearFocus(); historyOpen = true
                        }, modifier = Modifier.testTag("contacts.manage")) { Text("历史记录") }
                        tools()
                    }
                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = .45f))
                    PrivateMessages(state, role.name, Modifier.weight(1f), onRecall = { id ->
                        if (canDelete) { focus.clearFocus(); pendingDelete = setOf(id) }
                    })
                    if (state.ready) ChatInputField(state.draft, false, editable = !state.sending && !state.loading && !state.deleting,
                        canSend = state.draft.isNotBlank() && !state.deleting, generating = state.sending,
                        fieldTag = "contacts.input", actionTag = "contacts.send", onChange = state::edit,
                        onSend = state::send, onStop = state::stop, label = "发消息")
                    if (historyOpen) ContactHistoryDialog(state, role.name,
                        onClose = { historyOpen = false }, onDelete = { pendingDelete = it })
                    pendingDelete?.let { ids ->
                        AlertDialog(onDismissRequest = { pendingDelete = null },
                            title = { Text(if (ids.size == 1) "撤回该回合？" else "删除选中的 ${ids.size} 个回合？") },
                            text = { Text("每个回合的你的消息和角色回复都会从本机聊天记录中删除，无法恢复。这是系统操作，不会成为剧情事件；已写入正文或成章的内容保留。") },
                            confirmButton = {
                                TextButton(enabled = canDelete, modifier = Modifier.testTag("contacts.delete.confirm"), onClick = {
                                    pendingDelete = null
                                    state.delete(ids)
                                }) { Text("确认删除", color = colors.error) }
                            },
                            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } })
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("聊天", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    copy?.let { Text(it.name, Modifier.widthIn(max = 150.dp), style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    tools()
                }
                when {
                    copies == Directory.Loading || roles == Directory.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    copies == Directory.Failure || roles == Directory.Failure -> CenterNote("暂时无法读取通讯录", "重试") { refresh++ }
                    copies is Directory.Found && copies.rows.isEmpty() -> CenterNote("还没有创作副本", if (nav != null) "去主线" else null) {
                        nav?.select(Page.STUDIO)
                    }
                    copy == null -> CenterNote("选择一个副本，查看其中的角色", "选择副本") { picking = true }
                    roles is Directory.Found && roles.rows.isEmpty() -> CenterNote("这个副本还没有角色")
                    roles is Directory.Found -> LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("contacts.roles")) {
                        items(roles.rows, key = { it.id }) { person ->
                            Row(Modifier.fillMaxWidth().clickable { peerCopy = copy.id; roleId = person.id }.heightIn(min = 62.dp)
                                .padding(horizontal = 8.dp, vertical = 6.dp).testTag("contacts.role." + person.id),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Box(Modifier.size(38.dp).background(colors.secondaryContainer.copy(alpha = .7f), CircleShape),
                                    contentAlignment = Alignment.Center) {
                                    Text(remember(person.name) { contactInitial(person.name) }, Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.titleSmall, color = colors.onSecondaryContainer)
                                }
                                Text(person.name, Modifier.weight(1f), style = writeBodyStyle(MaterialTheme.typography.bodyLarge))
                            }
                            HorizontalDivider(Modifier.padding(start = 58.dp), color = colors.outlineVariant.copy(alpha = .4f))
                        }
                    }
                }
            }
        }
        if (picking) AdaptiveConversationOverlay("选择副本", !changing, { picking = false }, "contacts.copies") {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("选择副本", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    IconButton(enabled = !changing, onClick = { picking = false }) {
                        Icon(painterResource(R.drawable.ic_home_close), "关闭", Modifier.size(18.dp))
                    }
                }
                if (pickError) Text("副本已更改，请重新选择", color = colors.error)
                when (copies) {
                    Directory.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    Directory.Failure -> TextButton(onClick = { refresh++ }) { Text("重试") }
                    is Directory.Found -> LazyColumn {
                        items(copies.rows, key = { it.id }) { choice ->
                            Row(Modifier.fillMaxWidth().clickable(enabled = !changing) {
                                changing = true; pickError = false
                                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                                    try {
                                        port.select(choice.id)
                                        if (copyId != choice.id) { roleId = null; peerCopy = null }
                                        picking = false; refresh++
                                    } catch (e: CancellationException) { throw e }
                                    catch (e: Exception) { pickError = true; refresh++ }
                                    finally { changing = false }
                                }
                            }.heightIn(min = 48.dp).padding(horizontal = 8.dp).testTag("contacts.copy." + choice.id),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(choice.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    color = if (choice.id == copyId) colors.primary else colors.onSurface)
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun contactInitial(name: String): String {
    val clean = name.trim()
    if (clean.isEmpty()) return "·"
    val breaks = android.icu.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
    breaks.setText(clean)
    breaks.first()
    return clean.substring(0, breaks.next())
}

@Composable
private fun ColumnScope.CenterNote(text: String, action: String? = null, click: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (action != null) TextButton(onClick = click) { Text(action) }
    }
}

@Composable
private fun PrivateMessages(thread: PrivateThread, name: String, modifier: Modifier, onRecall: (String) -> Unit) {
    val connected = thread.ready
    val list = rememberLazyListState()
    LaunchedEffect(thread.turns.lastOrNull()?.id, thread.sending) {
        val count = thread.turns.size + if (thread.sending) 1 else 0
        if (count > 0) list.scrollToItem(count - 1)
    }
    Box(modifier.fillMaxWidth()) {
        if (connected && (thread.turns.isNotEmpty() || thread.sending)) {
            LazyColumn(Modifier.fillMaxSize().testTag("contacts.history"), state = list,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(thread.turns, key = { it.id }) { turn ->
                    Bubble(turn.userText, true, tag = "contacts.bubble.user." + turn.id,
                        action = {
                            RecallTurnButton(turn.id, !thread.loading && !thread.sending && !thread.deleting,
                                onClick = { onRecall(turn.id) })
                        })
                    Spacer(Modifier.height(8.dp))
                    Bubble(turn.reply, false, tag = "contacts.bubble.role." + turn.id)
                }
                if (thread.sending) item("pending") {
                    Bubble(thread.draft, true)
                    Text("对方正在输入…", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else if (!thread.loading && connected) {
            Text("给" + name + "发条消息吧", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium)
        }
        if (thread.loading || thread.deleting) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
    }
    thread.issue?.let { problem ->
        Row(Modifier.fillMaxWidth().keepContentDrag(), verticalAlignment = Alignment.CenterVertically) {
            Text(problem, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (!thread.ready || thread.sendError) TextButton(onClick = { if (!thread.ready) thread.open() else thread.send() }) {
                Text(if (thread.ready) "重新发送" else "重试")
            }
        }
    }
}

@Composable
private fun ContactHistoryDialog(thread: PrivateThread, name: String, onClose: () -> Unit, onDelete: (Set<String>) -> Unit) {
    val ids = thread.turns.map { it.id }.toSet()
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(ids) { selected = selected intersect ids; expanded = expanded intersect ids }
    val validSelection = selected intersect ids
    val available = !thread.sending && !thread.loading && !thread.deleting
    AlertDialog(onDismissRequest = { if (!thread.deleting) onClose() },
        title = { Text("$name · 聊天历史") },
        text = {
            Column(Modifier.fillMaxWidth().testTag("contacts.manage.dialog"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${thread.turns.size} 个完整回合", style = MaterialTheme.typography.labelLarge)
                if (thread.deleting) LinearProgressIndicator(Modifier.fillMaxWidth())
                thread.issue?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (ids.isEmpty()) Text("暂无聊天记录。")
                else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = available, onClick = { selected = if (validSelection == ids) emptySet() else ids }) {
                            Text(if (validSelection == ids) "取消全选" else "全选")
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(enabled = available, modifier = Modifier.testTag("contacts.clearHistory"), onClick = { onDelete(ids) }) {
                            Text("清空历史", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    LazyColumn(Modifier.heightIn(max = 330.dp).testTag("contacts.manage.list"),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(thread.turns.asReversed(), key = { it.id }) { turn ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                Checkbox(checked = turn.id in validSelection, enabled = available,
                                    modifier = Modifier.testTag("contacts.select." + turn.id),
                                    onCheckedChange = { checked -> selected = if (checked) selected + turn.id else selected - turn.id })
                                Column(Modifier.weight(1f).clickable {
                                    expanded = if (turn.id in expanded) expanded - turn.id else expanded + turn.id
                                }, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    val lines = if (turn.id in expanded) Int.MAX_VALUE else 3
                                    Text("我：" + turn.userText, maxLines = lines, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium)
                                    Text("$name：" + turn.reply, maxLines = lines, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = available && validSelection.isNotEmpty(), modifier = Modifier.testTag("contacts.deleteSelected"),
                onClick = { onDelete(validSelection) }) { Text("删除选中 (${validSelection.size})") }
        },
        dismissButton = { TextButton(enabled = !thread.deleting, onClick = onClose) { Text("关闭") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecallTurnButton(id: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val label = "撤回本回合"
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(enabled = enabled, onClick = onClick,
            modifier = Modifier.size(48.dp).testTag("contacts.recall." + id),
            colors = IconButtonDefaults.iconButtonColors(contentColor = colors.onSurfaceVariant)) {
            Icon(painterResource(R.drawable.ic_contact_recall), contentDescription = label, modifier = Modifier.size(17.dp))
        }
    }
}

@Composable
private fun Bubble(text: String, mine: Boolean, tag: String? = null, action: (@Composable () -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalWriteDarkTheme.current
    // Accent ink for the player, a quieter paper surface for the other character.
    // In night mode use a softened purple rather than the very bright accent swatch.
    val fill = if (!mine) colors.surface else if (dark)
        lerp(colors.primaryContainer, colors.primary, .23f) else lerp(colors.primary, colors.primaryContainer, .06f)
    val ink = if (!mine) colors.onSurface else if (dark) colors.onPrimaryContainer else colors.onPrimary
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        val bubbleWidth = if (action == null) maxWidth * .82f
            else minOf(maxWidth * .82f, (maxWidth - 48.dp).coerceAtLeast(1.dp))
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
            action?.invoke()
            Surface(modifier = Modifier.widthIn(max = bubbleWidth).then(if (tag != null) Modifier.testTag(tag) else Modifier),
                shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp,
                    bottomEnd = if (mine) 5.dp else 18.dp, bottomStart = if (mine) 18.dp else 5.dp),
                color = fill, contentColor = ink,
                border = if (mine) null else BorderStroke(.8.dp, colors.outlineVariant)) {
                SelectionContainer {
                    Text(text, Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        style = writeBodyStyle(MaterialTheme.typography.bodyLarge))
                }
            }
        }
    }
}
