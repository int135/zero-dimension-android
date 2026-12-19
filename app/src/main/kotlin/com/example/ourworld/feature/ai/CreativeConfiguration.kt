package com.example.ourworld.feature.ai

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ourworld.core.data.ApiError
import com.example.ourworld.core.data.LocalModelClient
import com.example.write.LocalCreativeNav
import com.example.write.CompactCopyButton
import com.example.write.Page
import com.example.write.OpenMenuButton
import com.example.write.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class CreativeConfigSection(val label: String, val icon: Int) {
    ROLES("角色设定", R.drawable.ic_ai_personality),
    STORY("剧情概要", R.drawable.ic_ai_history),
    WORLD("世界观与文风", R.drawable.ic_home_drawer_sparkles),
}

internal data class CreativeConfigTarget(
    val copyId: String,
    val threadId: String? = null,
    val first: CreativeConfigSection? = null,
)

@Composable
internal fun CreativeConfigScreen(onOpenMenu: () -> Unit) =
    CreativeConfiguration(target = null, onOpenMenu = onOpenMenu, onClose = {})

@Composable
internal fun CreativeConfigFromChat(target: CreativeConfigTarget, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                CreativeConfiguration(target, onOpenMenu = {}, onClose)
            }
        }
    }
}

@Composable
private fun CreativeConfiguration(target: CreativeConfigTarget?, onOpenMenu: () -> Unit, onClose: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { CreativeStore.get(app) }
    val scope = rememberCoroutineScope()
    var copies by remember { mutableStateOf<List<CreativeCopy>?>(null) }
    var selectedId by rememberSaveable(target?.copyId) { mutableStateOf(target?.copyId) }
    var section by rememberSaveable(target?.first) { mutableStateOf(target?.first) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var changing by remember { mutableStateOf(false) }
    if (target == null) com.example.write.SaveBeforeDrawerNavigation { next -> if (!changing) next() }
    // A pinned conversation is immutable; a standalone settings page follows the shared choice.
    LaunchedEffect(store, retry) {
        try {
            val available = store.copies()
            if (target == null && available.isNotEmpty()) {
                val editorCopy = store.selected()
                selectedId = available.firstOrNull { it.id == editorCopy }?.id ?: available.first().id
            }
            copies = available
            loadError = null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            loadError = "暂时无法读取创作副本"
        }
    }
    val selected = copies?.firstOrNull { it.id == selectedId }
    val repo = remember(app, store, selected) { selected?.let { CreativeRepository(store, LocalModelClient(app), it) } }
    AiLayout(Modifier.testTag("creative.settings.screen")) {
        val nav = LocalCreativeNav.current
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (target == null) OpenMenuButton(onOpenMenu)
            else IconButton(onClick = onClose) { Icon(painterResource(R.drawable.ic_world_back), "返回") }
            Text(if (target == null) "创作设定" else selected?.name ?: "创作设定", Modifier.weight(1f).padding(start = 6.dp),
                style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (target != null) IconButton(onClick = onClose) {
                Icon(painterResource(R.drawable.ic_home_close), "关闭创作设定")
            } else CompactCopyButton(selected?.name, "creative.settings.pick-copy", !copies.isNullOrEmpty()) { picking = true }
        }
        loadError?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { retry++; loadError = null }) { Text("重试") }
        }
        if (copies == null && loadError == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (selected != null && target == null) CreativeConfigOverview(selected.name) { section = it }
        else if (selected != null) CreativeConfigSections(onClick = { section = it })
        else if (copies != null && target == null && loadError == null) {
            Text("还没有创作副本", style = MaterialTheme.typography.titleMedium)
            if (nav != null) TextButton(onClick = { nav.select(Page.STUDIO) }) { Text("前往 AI 创作") }
        } else if (copies != null && target != null) Text("这个创作副本已不存在。")
    }
    if (target == null && picking) AlertDialog(
        onDismissRequest = { if (!changing) picking = false }, title = { Text("选择副本") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("creative.settings.copies")) {
                items(copies.orEmpty(), key = { it.id }) { copy ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !changing, role = Role.Button) {
                        changing = true
                        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                            try {
                                store.select(copy.id)
                                section = null; selectedId = copy.id; picking = false; loadError = null
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { loadError = "副本已更改，请重新选择"; picking = false; retry++ }
                            finally { changing = false }
                        }
                    }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = copy.id == selectedId, onClick = null)
                        Text(copy.name, Modifier.padding(start = 12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !changing, onClick = { picking = false }) { Text("关闭") } },
    )
    val dismiss: () -> Unit = { section = null }
    if (repo != null && selected != null) when (section) {
        CreativeConfigSection.ROLES -> CreativeSettingsDialog(repo, null, onDismiss = dismiss)
        CreativeConfigSection.STORY -> CreativeStoryLibraryDialog(repo, scope, onClose = dismiss)
        CreativeConfigSection.WORLD -> AiPromptDialog(repo, onDismiss = dismiss)
        null -> Unit
    }
}

/** The editor's current copy supplies the initial context. Browsing here never changes it. */
@Composable
private fun CreativeConfigOverview(copyName: String, onClick: (CreativeConfigSection) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 290.dp && LocalDensity.current.fontScale < 1.4f) 2 else 1
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("creative.settings.sections"),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(copyName, Modifier.padding(start = 2.dp, top = 2.dp, bottom = 4.dp),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            CreativeConfigSection.entries.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.forEach { entry ->
                        Surface(modifier = Modifier.weight(1f), color = colors.primary.copy(alpha = .055f),
                            shape = RoundedCornerShape(8.dp)) {
                            Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { onClick(entry) }
                                .padding(horizontal = 15.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                Icon(painterResource(entry.icon), null, Modifier.size(20.dp), tint = colors.primary)
                                Text(entry.label, style = MaterialTheme.typography.titleSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CreativeConfigSections(onClick: (CreativeConfigSection) -> Unit) {
    Column(Modifier.fillMaxWidth().testTag("creative.settings.sections"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        CreativeConfigSection.entries.forEach { entry ->
            CreativeConfigRow(entry.label, entry.icon, onClick = { onClick(entry) })
        }
    }
}

@Composable
private fun CreativeConfigRow(label: String, icon: Int, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}
