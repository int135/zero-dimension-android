package com.example.write.novel

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.write.translation.TranslationParagraph
import com.example.write.translation.translationParagraphs
import com.example.write.writeBodyStyle
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ourworld.feature.ai.AiLayout
import com.example.write.LocalWriteDrawerIsOpen
import com.example.write.OpenMenuButton
import com.example.write.R
import com.example.write.SaveBeforeDrawerNavigation
import com.example.write.keepContentDrag
import com.example.write.localai.AiSettings

@Composable
internal fun NovelScreen(onOpenMenu: () -> Unit) {
    val ui = rememberNovelController(null)
    SaveBeforeDrawerNavigation(ui::beforeExit)
    BackHandler(enabled = !LocalWriteDrawerIsOpen.current && (ui.stage != NovelStage.CHAPTERS || ui.work != null)) {
        ui.handleBack {}
    }
    NovelContent(ui, onOpenMenu, onClose = {})
}

@Composable
internal fun NovelFromChat(cutoff: NovelCutoff, onClose: () -> Unit) {
    val ui = rememberNovelController(cutoff)
    Dialog(
        onDismissRequest = { ui.handleBack(onClose) },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                NovelContent(ui, onOpenMenu = {}, onClose = onClose)
            }
        }
    }
}

@Composable
private fun rememberNovelController(cutoff: NovelCutoff?): NovelUiController {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val ui = remember(app, cutoff, scope) {
        NovelUiController(AndroidNovelUiStore(app),
            { range, progress -> NovelChapterWriter(app).write(range, progress) }, scope, cutoff)
    }
    LaunchedEffect(ui) { ui.start() }
    return ui
}

@Composable
internal fun NovelContent(ui: NovelUiController, onOpenMenu: () -> Unit, onClose: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val revision by AiSettings.changes.collectAsState()
    val online = remember(app, revision) { AiSettings.read(app).enabled }
    val book = ui.book
    Box(Modifier.fillMaxSize().then(if (ui.stage != NovelStage.CHAPTERS || ui.work != null) Modifier.keepContentDrag() else Modifier).imePadding().testTag("novel.screen")) {
        AiLayout(Modifier) {
            NovelHeader(ui, onOpenMenu, onClose)
            if (ui.work == NovelWork.LOADING || ui.work == NovelWork.SAVING) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            ui.error?.takeIf { ui.copies == null }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            when (ui.stage) {
                NovelStage.CHAPTERS -> ChapterIndex(ui, book, Modifier.weight(1f))
                NovelStage.MATERIALS -> MaterialIndex(ui, book, Modifier.weight(1f))
                NovelStage.PREVIEW -> ChapterPreview(ui, online, Modifier.weight(1f))
                NovelStage.DRAFT -> DraftEditor(ui, Modifier.weight(1f))
                NovelStage.READ -> ReadAccepted(ui, Modifier.weight(1f))
            }
        }
    }
    ui.copies?.let { CopyPicker(ui, it) }
    if (ui.confirmExit != null) {
        AlertDialog(
            onDismissRequest = ui::dismissExit,
            title = { Text("放弃未采纳的草稿？") },
            dismissButton = { TextButton(onClick = ui::dismissExit) { Text("继续编辑") } },
            confirmButton = { TextButton(onClick = ui::discard) { Text("放弃") } },
        )
    }
}

@Composable
private fun NovelHeader(ui: NovelUiController, onOpenMenu: () -> Unit, onClose: () -> Unit) {
    val nav = com.example.write.LocalCreativeNav.current
    val label = when (ui.stage) {
        NovelStage.CHAPTERS -> "小说章节"
        NovelStage.MATERIALS -> "选择截止消息"
        NovelStage.PREVIEW -> "到这里成章"
        NovelStage.DRAFT -> "编辑章节草稿"
        NovelStage.READ -> "小说章节"
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (ui.stage == NovelStage.CHAPTERS && ui.origin == null) OpenMenuButton(onOpenMenu)
        else IconButton(enabled = ui.work == null, onClick = { ui.handleBack(onClose) }) {
            Icon(painterResource(R.drawable.ic_world_back), "返回")
        }
        Text(label, Modifier.weight(1f).padding(start = 6.dp),
            style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (ui.stage == NovelStage.CHAPTERS && nav != null && ui.origin == null) {
            com.example.write.CompactCopyButton(ui.book?.copyName, "novel.copy", ui.work == null, ui::chooseCopy)
        } else if (ui.stage == NovelStage.CHAPTERS) {
            val name = ui.book?.copyName ?: "副本"
            TextButton(onClick = ui::chooseCopy, enabled = ui.work == null,
                modifier = Modifier.widthIn(max = 144.dp).testTag("novel.copy")) {
                Text("$name ▾", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ChapterIndex(ui: NovelUiController, book: NovelBook?, modifier: Modifier) {
    if (book == null) {
        if (ui.error != null) TextButton(onClick = ui::start) { Text("重试") }
        Spacer(modifier)
        return
    }
    Button(ui::openMaterials, enabled = ui.work == null, modifier = Modifier.testTag("novel.materials")) {
        Text("从对话成章")
    }
    if (book.chapters.isEmpty()) {
        Column(modifier.fillMaxWidth().padding(12.dp)) {
            Text("还没有章节", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else LazyColumn(modifier.fillMaxWidth().testTag("novel.chapters")) {
        itemsIndexed(book.chapters, key = { _, item -> item.id }) { index, chapter ->
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { ui.openChapter(chapter) }
                .heightIn(min = 58.dp).padding(vertical = 8.dp, horizontal = 12.dp),
                verticalArrangement = Arrangement.Center) {
                Text("第 ${index + 1} 章", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary)
                Text(chapter.title, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun CopyPicker(ui: NovelUiController, copies: List<NovelCopyChoice>) {
    AlertDialog(
        onDismissRequest = ui::hideCopies,
        title = { Text("创作副本") },
        text = {
            Column {
                ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(copies, key = { it.id }) { copy ->
                        TextButton(onClick = { ui.selectCopy(copy.id) }, enabled = ui.work == null,
                            modifier = Modifier.fillMaxWidth()) {
                            Text(copy.name, Modifier.fillMaxWidth(),
                                color = if (copy.id == ui.book?.copyId) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = ui::hideCopies, enabled = ui.work == null) { Text("关闭") } },
    )
}

@Composable
private fun MaterialIndex(ui: NovelUiController, book: NovelBook?, modifier: Modifier) {
    if (book == null || book.materials.isEmpty()) {
        Column(modifier.fillMaxWidth().padding(12.dp)) {
            Text("暂无未成章的对话。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(modifier.fillMaxWidth().testTag("novel.sources")) {
        if (book.legacy) item {
            Text("旧对话缺少跨来源时间，按各来源内的原顺序排列。", Modifier.padding(8.dp),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(book.materials, key = { it.seq }) { material ->
            MaterialRow(material, Modifier.clickable(enabled = ui.work == null, role = Role.Button) {
                ui.preview(material.seq)
            })
            HorizontalDivider()
        }
        if (book.hasMoreMaterials) item {
            Text("成章后可继续选择后面的素材。", Modifier.padding(8.dp))
        }
    }
}

internal fun originLabel(material: NovelMaterial) =
    (listOf(when (material.source) {
        NovelSource.CREATIVE -> "AI 创作"
        NovelSource.SCENE -> "多人场景"
        NovelSource.CONTACT -> "角色通讯录"
    }) +
        listOf(material.place, material.conversation, material.speaker).filter { it.isNotBlank() }).joinToString(" · ")

@Composable
private fun MaterialRow(material: NovelMaterial, modifier: Modifier = Modifier, lines: Int = 3) {
    Column(Modifier.fillMaxWidth().then(modifier).padding(vertical = 8.dp, horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(originLabel(material), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(material.text, style = MaterialTheme.typography.bodyMedium, maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ChapterPreview(ui: NovelUiController, online: Boolean, modifier: Modifier) {
    val range = ui.window
    if (range == null) {
        if (ui.error != null && ui.origin != null) TextButton(ui::start) { Text("重试") }
        Spacer(modifier)
        return
    }
    var showMaterials by remember(range.token) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(nextNovelChapterLabel(ui.book), style = MaterialTheme.typography.headlineSmall)
        range.previous?.let { Text("接续：${it.title}", maxLines = 2, overflow = TextOverflow.Ellipsis) }
        val creative = remember(range) { range.materials.count { it.source == NovelSource.CREATIVE } }
        val contact = range.materials.count { it.source == NovelSource.CONTACT }
        val scene = range.materials.size - creative - contact
        Text("本章素材 ${range.materials.size} 条 · 创作 $creative · 场景 $scene" + if (contact == 0) "" else " · 私聊 $contact")
        range.materials.lastOrNull()?.let { endpoint ->
            Text("截止到", style = MaterialTheme.typography.labelMedium)
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
                MaterialRow(endpoint)
            }
        }
        TextButton(onClick = { showMaterials = true }, enabled = ui.work == null) { Text("查看取材") }
        if (online) Text("生成会把本章素材和上一章末尾发给已配置的 API。",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        val p = ui.progress
        if (ui.work == NovelWork.WRITING) {
            if (p != null && p.total > 0) {
                LinearProgressIndicator(progress = { p.finished.toFloat().div(p.total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth())
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(p?.message ?: "正在生成…", style = MaterialTheme.typography.labelMedium)
        }
    }
    if (ui.work == NovelWork.WRITING) OutlinedButton(ui::stop) { Text("停止生成") }
    else Button(ui::generate, enabled = ui.work == null, modifier = Modifier.testTag("novel.generate")) {
        Text("生成章节草稿")
    }
    if (showMaterials) AlertDialog(
        onDismissRequest = { showMaterials = false },
        title = { Text("本章取材") },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp).testTag("novel.preview-sources")) {
                items(range.materials, key = { it.seq }) { entry ->
                    MaterialRow(entry, lines = Int.MAX_VALUE)
                    HorizontalDivider()
                }
            }
        },
        confirmButton = { TextButton(onClick = { showMaterials = false }) { Text("关闭") } },
    )
}

@Composable
private fun DraftEditor(ui: NovelUiController, modifier: Modifier) {
    val focus = LocalFocusManager.current
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(ui.title, { if (it.length <= maxOf(80, ui.title.length)) ui.title = it }, enabled = ui.work == null,
            singleLine = true, modifier = Modifier.fillMaxWidth().testTag("novel.title"), label = { Text("章节标题") })
        OutlinedTextField(ui.body, { if (it.length <= maxOf(60_000, ui.body.length)) ui.body = it }, enabled = ui.work == null,
            minLines = 8, maxLines = 22, modifier = Modifier.fillMaxWidth().testTag("novel.body"),
            label = { Text("正文") }, textStyle = writeBodyStyle())
        Text("${ui.body.length} 字符", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Button(onClick = { focus.clearFocus(); ui.save() }, enabled = ui.work == null && ui.title.isNotBlank() && ui.title.length <= 80 && ui.body.isNotBlank() && ui.body.length <= 60_000,
        modifier = Modifier.testTag("novel.adopt")) {
        Text("采纳为" + nextNovelChapterLabel(ui.book))
    }
}

@Composable
private fun ReadAccepted(ui: NovelUiController, modifier: Modifier) {
    val chapter = ui.chapter ?: return
    val index = ui.book?.chapters?.indexOfFirst { it.id == chapter.id } ?: -1
    val paragraphs = remember(chapter.id, chapter.text) { translationParagraphs(chapter.text) }
    LazyColumn(modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            if (index >= 0) Text("第 ${index + 1} 章", color = MaterialTheme.colorScheme.primary)
            Text(chapter.title, style = MaterialTheme.typography.headlineSmall)
        }
        items(paragraphs) { text ->
            TranslationParagraph(text, style = writeBodyStyle(MaterialTheme.typography.bodyLarge))
        }
    }
}
