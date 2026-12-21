package com.example.write.contacts

import androidx.activity.compose.BackHandler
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
                Icon(painterResource(R.drawable.ic_world_more), "更多角色聊天工具")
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
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { focus.clearFocus(); roleId = null }, modifier = Modifier.testTag("contacts.back")) {
                            Icon(painterResource(R.drawable.ic_world_back), "返回通讯录", Modifier.size(20.dp))
                        }
                        Text(role.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        tools()
                    }
                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = .45f))
                    PrivateMessages(state, role.name, Modifier.weight(1f))
                    if (state.ready) ChatInputField(state.draft, false, editable = !state.sending && !state.loading,
                        canSend = state.draft.isNotBlank(), generating = state.sending,
                        fieldTag = "contacts.input", actionTag = "contacts.send", onChange = state::edit,
                        onSend = state::send, onStop = state::stop, label = "发消息")
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("角色聊天", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    copy?.let { Text(it.name, Modifier.widthIn(max = 150.dp), style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    tools()
                }
                when {
                    copies == Directory.Loading || roles == Directory.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    copies == Directory.Failure || roles == Directory.Failure -> CenterNote("暂时无法读取通讯录", "重试") { refresh++ }
                    copies is Directory.Found && copies.rows.isEmpty() -> CenterNote("还没有创作副本", if (nav != null) "去 AI 创作" else null) {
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
private fun PrivateMessages(thread: PrivateThread, name: String, modifier: Modifier) {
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
                    Bubble(turn.userText, true)
                    Spacer(Modifier.height(6.dp))
                    Bubble(turn.reply, false)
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
        if (thread.loading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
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
private fun Bubble(text: String, mine: Boolean) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(modifier = Modifier.widthIn(max = maxWidth * .84f),
            shape = RoundedCornerShape(15.dp, 15.dp, if (mine) 4.dp else 15.dp, if (mine) 15.dp else 4.dp),
            color = if (mine) colors.primaryContainer else colors.surfaceContainerHigh,
            contentColor = if (mine) colors.onPrimaryContainer else colors.onSurface) {
            SelectionContainer { Text(text, Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                style = writeBodyStyle(MaterialTheme.typography.bodyLarge)) }
        }
    }
}
