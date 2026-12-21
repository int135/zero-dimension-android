package com.example.ourworld.feature.ai

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ourworld.core.data.LocalModelClient
import com.example.write.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// 三个入口都以当前选中副本为准，不在聊天页之间增加额外滑动页。
@Composable
internal fun CreativeConfigScreen(page: Page, onOpenMenu: () -> Unit, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { CreativeStore.get(app) }
    val scope = rememberCoroutineScope()
    val roles = page == Page.CREATIVE_CONFIG
    val style = page == Page.STYLE_CONFIG
    val title = if (roles) "角色" else if (style) "文风" else "世界"
    var copies by remember { mutableStateOf<List<CreativeCopy>?>(null) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf(false) }
    var changing by remember { mutableStateOf(false) }
    LaunchedEffect(store, retry) {
        try {
            val list = store.copies()
            selectedId = if (list.isEmpty()) null else store.selected()
            copies = list
            loadError = null
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { loadError = "暂时无法读取创作副本" }
    }
    val selected = copies?.firstOrNull { it.id == selectedId }
    val repo = remember(selected) { selected?.let { CreativeRepository(store, LocalModelClient(app), it) } }
    val editor = remember(repo, page) { WritingEditor() }
    fun leave(next: () -> Unit) {
        if (!changing && !editor.busy) {
            if (!roles && repo != null && editor.dirty) editor.save(scope, repo, style, next)
            else next()
        }
    }
    SaveBeforeDrawerNavigation { leave(it) }
    BackHandler(enabled = !LocalWriteDrawerIsOpen.current) { leave(onBack) }
    AiLayout(Modifier.imePadding().testTag("creative.settings.screen")) {
        val nav = LocalCreativeNav.current
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OpenMenuButton(onOpenMenu)
            Text(title, Modifier.weight(1f).padding(start = 6.dp), style = MaterialTheme.typography.titleLarge)
            if (!roles && selected != null) TextButton(enabled = editor.dirty && !editor.busy,
                onClick = { editor.save(scope, requireNotNull(repo), style) {} },
                modifier = Modifier.testTag("creative.settings.save")) { Text(if (editor.busy) "保存中" else "保存") }
            CompactCopyButton(selected?.name, "creative.settings.pick-copy", !changing && !editor.busy && !copies.isNullOrEmpty()) {
                leave { picking = true }
            }
        }
        loadError?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { retry++ }) { Text("重试") }
        }
        if (copies == null && loadError == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (selected != null && repo != null) key(selected.id) {
            Text(selected.name, style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (roles) CreativeSettingsDialog(repo, null, onDismiss = {}, embedded = true)
            else WritingFields(editor, repo, style)
        } else if (copies != null && loadError == null) {
            Text("还没有创作副本")
            if (nav != null) TextButton(onClick = { nav.select(Page.STUDIO) }) { Text("前往 AI 创作") }
        }
    }
    if (picking) AlertDialog(
        onDismissRequest = { if (!changing) picking = false }, title = { Text("选择副本") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("creative.settings.copies")) {
                items(copies.orEmpty(), key = { it.id }) { copy ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !changing, role = Role.Button) {
                        changing = true
                        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                            try {
                                store.select(copy.id)
                                selectedId = copy.id; picking = false; loadError = null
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
}
