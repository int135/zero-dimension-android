package com.example.write.reader

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.write.LocalWriteDarkTheme
import com.example.write.LocalWriteBodySize
import com.example.write.daylightPalette
import com.example.write.nightPalette
import com.example.write.nightPageSurface
import com.example.write.workspace.WorkspaceStore
import com.example.write.translation.TranslationParagraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext

private data class ReaderBook(
    val title: String,
    val plan: ReadingPlan,
    val start: ReadingSpot?,
    val style: ReaderStyle,
    val pins: Set<Pin>,
)

private data class Page(val ordinal: Int, val length: Int, val passages: List<Passage>)
private data class Jump(val spot: ReadingSpot, val sequence: Int = 0)

private fun WorkspaceStore.page(bookId: Long, plan: ReadingPlan, ordinal: Int): Page {
    val chapter = checkNotNull(chapter(plan.sections[ordinal].id))
    check(chapter.bookId == bookId)
    return Page(ordinal, chapter.body.length, splitPassages(chapter.body))
}

@Composable
fun ReaderScreen(
    store: WorkspaceStore,
    bookId: Long,
    chapterId: Long?,
    onBack: () -> Unit,
    onEdit: (bookId: Long, chapterId: Long?) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember(context) { ReaderPreferences(context) }
    val dark = LocalWriteDarkTheme.current
    var loaded by remember(store, bookId, chapterId) { mutableStateOf<ReaderBook?>(null) }
    var opened by rememberSaveable(bookId, chapterId) { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(store, bookId, chapterId, retry) {
        failed = false
        try {
            val selected = if (opened) null else chapterId
            loaded = withContext(Dispatchers.IO) {
                val title = checkNotNull(store.book(bookId)).title
                val volumes = store.volumes(bookId).associate { it.id to it.title }
                val plan = ReadingPlan(store.chapterIndex(bookId).map {
                    Section(it.id, it.title, volumes[it.volumeId].orEmpty(), it.wordCount)
                })
                ReaderBook(
                    title, plan, plan.locate(selected, prefs.spot(bookId)), prefs.style(dark),
                    prefs.pins(bookId).filterTo(mutableSetOf()) { plan.indexOf(it.chapter) != null },
                )
            }
            opened = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }

    val book = loaded
    when {
        failed -> ReaderMessage("无法读取作品，请重试。", onBack, "重试") { retry++ }
        book == null -> LoadingBook()
        book.start == null -> ReaderMessage("还没有章节", onBack, "前往写作") { onEdit(bookId, null) }
        else -> key(bookId, book) {
            var style by remember { mutableStateOf(book.style) }
            LaunchedEffect(dark) {
                if (!prefs.hasPaperOverride()) style = style.copy(paper = if (dark) 2 else 0)
            }
            var jump by remember { mutableStateOf(Jump(book.start)) }
            var pins by remember { mutableStateOf(book.pins) }
            var chrome by rememberSaveable { mutableStateOf(true) }
            MaterialTheme(colorScheme = readerPalette(style.paper)) {
                val colors = MaterialTheme.colorScheme
                Surface(Modifier.fillMaxSize().testTag("reader.screen"),
                    color = if (style.paper == 2) nightPageSurface else colors.surface,
                    contentColor = colors.onSurface) {
                    key(jump) {
                        var initial by remember { mutableStateOf<Page?>(null) }
                        var unavailable by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) {
                            try {
                                initial = withContext(Dispatchers.IO) { store.page(bookId, book.plan, jump.spot.ordinal) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                unavailable = true
                            }
                        }
                        val first = initial
                        when {
                            unavailable -> ReaderMessage("章节暂时无法读取。", onBack, "重试") {
                                jump = jump.copy(sequence = jump.sequence + 1)
                            }
                            first == null -> LoadingBook()
                            else -> ReadingWindow(
                                book, first, jump.spot, style, chrome, pins,
                                explicitSize = prefs.hasFontSizeOverride(),
                                load = { store.page(bookId, book.plan, it) },
                                save = { prefs.save(bookId, it) },
                                onJump = { jump = Jump(it, jump.sequence + 1) },
                                onStyle = { change ->
                                    val next = change.checked()
                                    val sizeChanged = next.size != style.size
                                    style = next
                                    prefs.style(next, sizeChanged)
                                },
                                onPins = { pins = it; prefs.savePins(bookId, it) },
                                toggle = { chrome = !chrome },
                                onBack = onBack,
                                onEdit = { onEdit(bookId, it) },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun readerPalette(paper: Int): ColorScheme = when (paper) {
    1 -> daylightPalette.copy(
        surface = Color(0xfff5e9d5), onSurface = Color(0xff392e23),
        primary = Color(0xff775024), onSurfaceVariant = Color(0xff6d5c49),
    )
    2 -> nightPalette
    else -> daylightPalette
}

@Composable
private fun LoadingBook() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
private fun ReaderMessage(text: String, onBack: () -> Unit, action: String, onAction: () -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text(text)
        TextButton(onClick = onAction) { Text(action) }
        TextButton(onClick = onBack) { Text("返回") }
    }
}

private fun Any.pageNumber() = (this as? String)?.substringBefore(':')?.toIntOrNull()

@Composable
private fun ReadingWindow(
    book: ReaderBook,
    initial: Page,
    start: ReadingSpot,
    style: ReaderStyle,
    chrome: Boolean,
    pins: Set<Pin>,
    explicitSize: Boolean,
    load: (Int) -> Page,
    save: (ReadingSpot) -> Unit,
    onJump: (ReadingSpot) -> Unit,
    onStyle: (ReaderStyle) -> Unit,
    onPins: (Set<Pin>) -> Unit,
    toggle: () -> Unit,
    onBack: () -> Unit,
    onEdit: (Long) -> Unit,
) {
    val plan = book.plan
    val chapters = plan.sections
    var pages by remember { mutableStateOf(listOf(initial)) }
    // A raw LazyListState deliberately avoids restoring stale absolute indices after a chapter move.
    val feed = remember {
        val part = initial.passages.indexAt(start.start)
        val exact = start.start == -1 || initial.passages.getOrNull(part)?.start == start.start
        LazyListState(part + 1, if (exact) start.pixels else 0)
    }
    var panel by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var fault by remember { mutableStateOf(false) }

    // Prepend/append whole chapters, retaining stable keys for the visible paragraphs. Scrolling
    // through a large import never materializes the entire novel in the Compose hierarchy or heap.
    LaunchedEffect(feed, retry) {
        fault = false
        snapshotFlow {
            val visible = feed.layoutInfo.visibleItemsInfo
            val from = visible.firstOrNull()?.key?.pageNumber()
            val to = visible.lastOrNull()?.key?.pageNumber()
            if (from == null || to == null) null else {
                val scrolling = feed.isScrollInProgress
                val next = plan.window(from, to)
                // While actively scrolling, defer pruning above the viewport and avoid interrupting
                // a fling with a prepend. At either edge we still load the next chapter immediately.
                if (!scrolling || !feed.canScrollBackward || !feed.canScrollForward) next
                else pages.first().ordinal..maxOf(pages.last().ordinal, next.last)
            }
        }.filterNotNull().collect { range ->
            val existing = pages
            if (range.first == existing.first().ordinal && range.last == existing.last().ordinal) return@collect
            try {
                val updated = withContext(Dispatchers.IO) {
                    range.map { i -> existing.firstOrNull { it.ordinal == i } ?: load(i) }
                }
                // If a fling outran the prefetch, never evict a still-visible chapter.
                if (feed.layoutInfo.visibleItemsInfo.all { (it.key.pageNumber() ?: -1) in range }) {
                    val anchor = feed.layoutInfo.visibleItemsInfo.firstOrNull { it.index == feed.firstVisibleItemIndex }
                        ?.key?.pageNumber() ?: return@collect
                    val oldCount = existing.takeWhile { it.ordinal < anchor }.sumOf { it.passages.size + 1 }
                    val newCount = updated.takeWhile { it.ordinal < anchor }.sumOf { it.passages.size + 1 }
                    val nextIndex = shiftedRow(feed.firstVisibleItemIndex, oldCount, newCount)
                    val pixels = feed.firstVisibleItemScrollOffset
                    pages = updated
                    if (newCount != oldCount) feed.requestScrollToItem(nextIndex, pixels)
                    fault = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fault = true
            }
        }
    }

    fun capture(): ReadingSpot? {
        val layout = feed.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.index == feed.firstVisibleItemIndex } ?: return null
        val index = item.key.pageNumber() ?: return null
        val page = pages.firstOrNull { it.ordinal == index } ?: return null
        val offset = (item.key as? String)?.substringAfter(':')?.toIntOrNull() ?: return null
        val pixels = feed.firstVisibleItemScrollOffset
        val piece = page.passages.getOrNull(page.passages.indexAt(offset))
        val read = if (piece == null) 0 else offset +
            (piece.text.length * pixels.toDouble() / item.size.coerceAtLeast(1)).toInt()
        return ReadingSpot(
            chapters[index].id, index, offset, pixels,
            plan.percent(index, read, page.length, !feed.canScrollForward),
        )
    }

    // apply() updates the in-process preference map before returning to the bookshelf.
    LaunchedEffect(feed) {
        snapshotFlow { if (feed.isScrollInProgress) null else capture() }.filterNotNull().collect { save(it) }
    }
    DisposableEffect(feed) {
        onDispose { capture()?.let(save) }
    }
    val current by remember {
        derivedStateOf {
            val point = capture() ?: start
            Triple(point.ordinal, point.start, point.percent)
        }
    }
    val (ordinal, offset, percent) = current
    val section = chapters[ordinal]
    val pin = Pin(section.id, offset)
    val family = if (style.serif) FontFamily.Serif else FontFamily.SansSerif
    val bodySp = if (explicitSize) style.size.toFloat() else LocalWriteBodySize.current.shiftSp(style.size.toFloat())

    fun go(i: Int) { chapters.getOrNull(i)?.let { onJump(ReadingSpot(it.id, i)) } }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (chrome) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("返回") }
                Column(Modifier.weight(1f)) {
                    Text(section.title, style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text((ordinal + 1).toString() + " / " + chapters.size + "  ·  " + percent + "%",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton({ onPins(if (pin in pins) pins - pin else pins + pin) }) {
                    Text(if (pin in pins) "已标记" else "标记")
                }
                TextButton({ onEdit(section.id) }, Modifier.testTag("reader.edit")) { Text("编辑") }
            }
        }
        LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth().height(2.dp))
        BoxWithConstraints(Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth()) {
            // Reserve room even while the next chapter is loading; a short selected chapter
            // or a bookmark near its end should not be pushed up to an earlier paragraph.
            val bottom = (maxHeight - 56.dp).coerceAtLeast(24.dp)
            LazyColumn(
                Modifier.fillMaxSize().testTag("reader.text").pointerInput(Unit) { detectTapGestures(onTap = { toggle() }) },
                state = feed, contentPadding = PaddingValues(start = 22.dp, end = 22.dp, bottom = bottom),
            ) {
                pages.forEach { page ->
                    val index = page.ordinal
                    val part = chapters[index]
                    item(key = "$index:-1", contentType = "chapter") {
                        Column(Modifier.fillMaxWidth().padding(top = 36.dp, bottom = 24.dp)) {
                            Text(part.volume, color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelLarge)
                            Text(part.title, Modifier.padding(top = 8.dp), fontFamily = family,
                                fontSize = (style.size + 6).sp, lineHeight = (style.size + 16).sp, fontWeight = FontWeight.Bold)
                            if (page.passages.isEmpty()) {
                                Text("此章暂无正文。", Modifier.padding(top = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    items(page.passages, key = { "$index:" + it.start }, contentType = { "text" }) { paragraph ->
                        TranslationParagraph(paragraph.text,
                            Modifier.fillMaxWidth().padding(bottom = if (paragraph.paragraphEnd) 10.dp else 0.dp),
                            style = LocalTextStyle.current.copy(fontSize = bodySp.sp, fontFamily = family,
                                lineHeight = (bodySp * style.leading / 10f).sp), onTap = toggle)
                    }
                }
            }
        }
        if (fault) {
            TextButton(onClick = { retry++ }) { Text("读取相邻章节失败，点此重试") }
        }
        if (chrome) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton({ go(ordinal - 1) }, enabled = ordinal > 0) { Text("上一章") }
                TextButton({ panel = "contents" }) { Text("目录") }
                TextButton({ panel = "style" }) { Text("样式") }
                TextButton({ go(ordinal + 1) }, enabled = ordinal < chapters.lastIndex) { Text("下一章") }
            }
        }
    }

    if (panel == "contents") ContentsDialog(
        book.title, plan, ordinal, pins,
        onDismiss = { panel = "" }, onRemove = { onPins(pins - it) },
        onSelect = { panel = ""; onJump(it) },
    )
    if (panel == "style") StyleDialog(style, onStyle) { panel = "" }
}
