package com.example.write.reader

import com.example.write.OpenMenuButton
import com.example.write.LocalWriteDrawerIsOpen
import com.example.write.R
import com.example.write.keepContentDrag
import com.example.write.tapOnlyTab
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.write.transfer.ExportBookButton
import com.example.write.transfer.ImportBookButton
import com.example.write.workspace.Book
import com.example.write.workspace.WorkspaceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ShelfEntry(val book: Book, val spot: ReadingSpot?)
private val orders = listOf("最近修改", "最近阅读", "按书名")

// 切页与新建/选文件分开：横滑和点击标签都不执行外部操作。
@Composable
private fun LibraryAction(label: String, active: Boolean, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val underline by animateDpAsState(if (active) 23.dp else 0.dp, tween(160), label = "书库短线")
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.tapOnlyTab().testTag(tag).semantics { selected = active; role = Role.Tab },
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = if (active) colors.onSurface else colors.onSurfaceVariant)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.titleMedium,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
            Spacer(Modifier.height(5.dp))
            Box(Modifier.width(underline).height(2.dp).background(colors.primary, RoundedCornerShape(1.dp)))
        }
    }
}

@Composable
fun LibraryScreen(
    store: WorkspaceStore,
    onEdit: (Long) -> Unit,
    onRead: (bookId: Long, chapterId: Long?) -> Unit,
    onOpenMenu: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember(context) { ReaderPreferences(context) }
    var refresh by remember { mutableIntStateOf(0) }
    var shelf by remember { mutableStateOf<List<ShelfEntry>?>(null) }
    var error by remember { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var importSelected by rememberSaveable { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }
    fun closeSearch() {
        searching = false
        query = ""
    }
    BackHandler(enabled = searching && !LocalWriteDrawerIsOpen.current) { closeSearch() }
    var sort by rememberSaveable { mutableIntStateOf(0) }
    var sorting by remember { mutableStateOf(false) }
    LaunchedEffect(store, refresh) {
        error = false
        try {
            shelf = withContext(Dispatchers.IO) { store.books().map { ShelfEntry(it, prefs.spot(it.id)) } }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = true
        }
    }

    val recent = remember(shelf) { shelf?.filter { it.spot != null && it.book.chapterCount > 0 }?.maxByOrNull { it.spot!!.viewed } }
    val matches = remember(shelf, query, sort) {
        val term = query.trim()
        val entries = shelf.orEmpty().filter { (book, _) ->
            book.title.contains(term, true) || book.author.contains(term, true) || book.description.contains(term, true)
        }
        when (sort) {
            1 -> entries.sortedByDescending { it.spot?.viewed ?: 0L }
            2 -> entries.sortedBy { it.book.title.lowercase() }
            else -> entries
        }
    }

    val shelfScroll = rememberLazyListState()
    fun selectPage(index: Int) {
        if (index == 1 && searching) closeSearch()
        importSelected = index == 1
    }
    Column(Modifier.fillMaxSize().testTag("library.pages")
        .padding(horizontal = 18.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OpenMenuButton(onOpenMenu)
            Row(Modifier.weight(1f).selectableGroup(), horizontalArrangement = Arrangement.Center) {
                LibraryAction("新建", !importSelected, "library.tab.new") { selectPage(0) }
                LibraryAction("导入", importSelected, "library.tab.import") { selectPage(1) }
            }
            IconButton(onClick = {
                if (searching) closeSearch() else { selectPage(0); searching = true }
            },
                modifier = Modifier.testTag("library.toggleSearch")) {
                Icon(painterResource(if (searching) R.drawable.ic_home_close else R.drawable.ic_library_search),
                    if (searching) "关闭搜索" else "搜索作品", Modifier.size(22.dp))
            }
        }
        if (searching) {
            OutlinedTextField(
                value = query, onValueChange = { query = it.take(256) },
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    .focusRequester(searchFocus).testTag("library.search").keepContentDrag(),
                placeholder = { Text("搜索书名、作者、简介") }, singleLine = true,
                shape = RoundedCornerShape(20.dp),
                trailingIcon = if (query.isBlank()) null else {
                    { TextButton({ query = "" }) { Text("清除") } }
                },
            )
            LaunchedEffect(Unit) { searchFocus.requestFocus() }
        }
        // Keep the SAF launcher and its in-flight preview across tab changes.
        ImportBookButton(store = store, onImported = { id ->
            closeSearch()
            refresh++
            onRead(id, null)
        }) { enabled, pick ->
            if (importSelected) {
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    .padding(start = 4.dp, top = 20.dp, end = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("从本机导入", style = MaterialTheme.typography.titleMedium)
                    Text("支持 TXT、Markdown 和作品归档。", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FilledTonalButton(onClick = pick, enabled = enabled, modifier = Modifier.testTag("library.import")) {
                        Text("选择文件")
                    }
                }
            }
        }
        if (!importSelected) {
            if (!searching) {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("我的书库", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { editing = 0L }, modifier = Modifier.testTag("library.new")) {
                        Text("＋ 新建作品")
                    }
                }
            }
            LazyColumn(
                state = shelfScroll, modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (error) {
                    item {
                        Text("暂时无法读取书库，请重试。", color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { refresh++ }) { Text("重试") }
                    }
                } else if (shelf == null) {
                    item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                } else if (shelf.isNullOrEmpty()) {
                    item {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 38.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            BookArt(0, Modifier.size(94.dp, 124.dp))
                            Text("从第一页开始", style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif)
                            Text("新建一本书，或导入 TXT、Markdown 和作品归档。", style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    if (recent != null && query.isBlank()) {
                        item("recent") {
                            Surface(
                                Modifier.fillMaxWidth().testTag("library.recent").clickable { onRead(recent.book.id, null) },
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("继续阅读", style = MaterialTheme.typography.labelLarge)
                                        Text(recent.book.title, Modifier.padding(vertical = 6.dp),
                                            style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val percent = recent.spot?.percent ?: 0
                                        LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                                    }
                                    Text((recent.spot?.percent ?: 0).toString() + "%", Modifier.padding(start = 18.dp),
                                        style = MaterialTheme.typography.titleMedium)
                                }
                            }
                        }
                    }
                    item("sort") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("共 " + matches.size + " 本", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Box {
                                TextButton({ sorting = true }) { Text(orders[sort] + " ▾") }
                                DropdownMenu(expanded = sorting, onDismissRequest = { sorting = false }) {
                                    orders.forEachIndexed { i, name ->
                                        DropdownMenuItem(text = { Text(name) }, onClick = { sort = i; sorting = false })
                                    }
                                }
                            }
                        }
                    }
                    if (matches.isEmpty()) item { Text("没找到相关作品。试试作者名或简介里的词。") }
                    items(matches, key = { it.book.id }) { entry ->
                        val book = entry.book
                        BookCard(entry,
                            onOpen = { if (book.chapterCount == 0) onEdit(book.id) else onRead(book.id, null) },
                            onEdit = { onEdit(book.id) }, onDetails = { editing = book.id })
                    }
                }
            }
        }
    }

    val target = editing
    if (target != null) {
        val existing = shelf?.firstOrNull { it.book.id == target }?.book
        if (target == 0L || existing != null) {
            key(target) {
                BookDialog(store, prefs, existing, onClose = { editing = null }) { created ->
                    editing = null
                    refresh++
                    if (created != null) {
                        query = ""
                        onEdit(created)
                    }
                }
            }
        }
    }
}

@Composable
private fun BookCard(entry: ShelfEntry, onOpen: () -> Unit, onEdit: () -> Unit, onDetails: () -> Unit) {
    val book = entry.book
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            Row(
                Modifier.fillMaxWidth().testTag("library.book." + book.id).clickable(onClick = onOpen)
                    .padding(top = 14.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BookArt(book.id, Modifier.size(64.dp, 86.dp))
                Column(Modifier.weight(1f).padding(start = 15.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(book.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (book.author.isNotBlank()) Text(book.author, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium)
                    Text(book.chapterCount.toString() + " 章  ·  " + book.wordCount + " 字",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(when {
                        book.chapterCount == 0 -> "尚未分章"
                        entry.spot == null -> "开始阅读"
                        else -> "上次读至 " + entry.spot.percent + "%"
                    }, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDetails) { Text("详情") }
                FilledTonalButton(onClick = onEdit) { Text("目录与写作") }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun BookArt(id: Long, modifier: Modifier) {
    val ink = when ((id % 4L).toInt()) {
        0 -> Color(0xff25675f)
        1 -> Color(0xff405979)
        2 -> Color(0xff8a554b)
        else -> Color(0xff746188)
    }
    Canvas(modifier.clip(RoundedCornerShape(3.dp, 9.dp, 9.dp, 3.dp)).background(ink)) {
        val w = size.width
        val h = size.height
        drawCircle(Color(0xfff6dba5), w * .145f, Offset(w * .67f, h * .29f))
        val hill = Path().apply {
            moveTo(0f, h * .7f)
            cubicTo(w * .4f, h * .72f, w * .56f, h * .32f, w, h * .46f)
            lineTo(w, h); lineTo(0f, h); close()
        }
        drawPath(hill, Color.White.copy(.26f))
        drawPath(Path().apply {
            moveTo(0f, h * .49f)
            cubicTo(w * .37f, h * .42f, w * .64f, h * .9f, w, h * .76f)
            lineTo(w, h); lineTo(0f, h); close()
        }, Color(0xff152b39).copy(.48f))
        drawLine(Color.White.copy(.35f), Offset(w * .12f, 0f), Offset(w * .12f, h), 1.dp.toPx())
    }
}

@Composable
private fun BookDialog(
    store: WorkspaceStore,
    prefs: ReaderPreferences,
    book: Book?,
    onClose: () -> Unit,
    onDone: (Long?) -> Unit,
) {
    var title by rememberSaveable { mutableStateOf(book?.title.orEmpty()) }
    var author by rememberSaveable { mutableStateOf(book?.author.orEmpty()) }
    var description by rememberSaveable { mutableStateOf(book?.description.orEmpty()) }
    var deleting by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun submit() {
        if (busy) return
        busy = true
        failure = null
        scope.launch {
            try {
                val created: Long? = withContext(Dispatchers.IO) {
                    when {
                        book == null -> store.createBook(title.trim(), author.trim(), description)
                        deleting -> {
                            store.deleteBook(book.id)
                            prefs.forget(book.id)
                            null
                        }
                        else -> {
                            store.updateBook(book.id, title.trim(), author.trim(), description)
                            null
                        }
                    }
                }
                onDone(created)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure = "操作未完成，请检查内容和可用空间后重试。"
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) { if (deleting) deleting = false else onClose() } },
        title = { Text(if (deleting) "删除作品？" else if (book == null) "新建作品" else "作品详情") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (deleting) {
                    Text("《" + book?.title + "》的章节、草稿、修订和阅读记录都将删除，无法撤销。可先返回详情导出。")
                } else {
                    OutlinedTextField(title, { if (it.length <= 256) title = it }, Modifier.fillMaxWidth().testTag("library.title"),
                        label = { Text("书名") }, enabled = !busy, singleLine = true)
                    OutlinedTextField(author, { if (it.length <= 256) author = it }, Modifier.fillMaxWidth(),
                        label = { Text("作者（选填）") }, enabled = !busy, singleLine = true)
                    OutlinedTextField(description, { if (it.length <= 20000) description = it }, Modifier.fillMaxWidth(),
                        label = { Text("简介（选填）") }, enabled = !busy, maxLines = 4)
                    if (book != null && !busy) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ExportBookButton(store = store, bookId = book.id)
                            TextButton({ deleting = true; failure = null }) {
                                Text("删除作品", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (deleting) {
                TextButton({ submit() }, enabled = !busy) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            } else {
                Button({ submit() }, Modifier.testTag("library.save"), enabled = !busy && title.isNotBlank()) {
                    Text(if (book == null) "创建" else "保存")
                }
            }
        },
        dismissButton = {
            TextButton({ if (deleting) deleting = false else onClose() }, enabled = !busy) { Text("取消") }
        },
    )
}
