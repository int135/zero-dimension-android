package com.example.write.reader

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ourworld.feature.ai.AiMessage
import com.example.ourworld.feature.ai.AiThread
import com.example.ourworld.feature.ai.CreativeCopy
import com.example.ourworld.feature.ai.CreativeStore
import com.example.ourworld.feature.ai.creativeBubbleFields
import com.example.ourworld.feature.ai.state.QuickNarrativeOutput
import com.example.write.LocalWriteDrawerIsOpen
import com.example.write.OpenMenuButton
import com.example.write.keepContentDrag
import com.example.write.writeBodyStyle
import com.example.write.writePageSurfaceColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

private class LocalCoverPicker : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private sealed interface ShelfLoad<out T> {
    data object Pending : ShelfLoad<Nothing>
    data object Failed : ShelfLoad<Nothing>
    data class Ready<T>(val value: T) : ShelfLoad<T>
}

@Composable
private fun <T> readShelf(vararg keys: Any?, load: suspend () -> T): State<ShelfLoad<T>> =
    produceState<ShelfLoad<T>>(ShelfLoad.Pending, *keys) {
        value = ShelfLoad.Pending
        try {
            value = ShelfLoad.Ready(load())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            value = ShelfLoad.Failed
        }
    }

/** A read-only projection of the mainline store. No workspace book or new chapter is created. */
@Composable
internal fun CreativeBookshelf(onOpenMenu: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { CreativeStore.get(app) }
    var retry by remember { mutableIntStateOf(0) }
    val loaded by readShelf(store, retry) { store.copiesWithSelection() }
    when (val result = loaded) {
        ShelfLoad.Pending -> ShelfStatus("正在读取书架")
        ShelfLoad.Failed -> Column(Modifier.fillMaxSize()) {
            OpenMenuButton(onOpenMenu)
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                TextButton(onClick = { retry++ }) { Text("无法读取书架，点击重试") }
            }
        }
        is ShelfLoad.Ready -> {
            val copies = result.value
            if (copies.isEmpty()) {
                Column(Modifier.fillMaxSize()) {
                    OpenMenuButton(onOpenMenu)
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("还没有创作副本", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                key(copies.map { it.first.id }) {
                    val initial = copies.indexOfFirst { it.second }.coerceAtLeast(0)
                    BookshelfPages(store, copies.map { it.first }, initial, onOpenMenu)
                }
            }
        }
    }
}

@Composable
private fun BookshelfPages(
    store: CreativeStore,
    copies: List<CreativeCopy>,
    initial: Int,
    onOpenMenu: () -> Unit,
) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = initial, pageCount = { copies.size })
    val current = copies[pager.currentPage.coerceIn(copies.indices)]
    var openCopyId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectCopy by remember { mutableStateOf(false) }
    var pendingCoverCopy by rememberSaveable { mutableStateOf<String?>(null) }
    val imageRevision = remember { mutableStateMapOf<String, Int>() }
    var importing by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf(false) }
    var lastCover by remember { mutableStateOf<CoverPreview?>(null) }

    val picker = rememberLauncherForActivityResult(LocalCoverPicker()) { uri ->
        val target = pendingCoverCopy
        pendingCoverCopy = null
        if (uri != null && target != null) {
            importing = true
            scope.launch {
                try {
                    saveBookshelfCover(app, target, uri)
                    imageRevision[target] = (imageRevision[target] ?: 0) + 1
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    importError = true
                } finally {
                    importing = false
                }
            }
        }
    }
    fun chooseCover(copyId: String) {
        if (pendingCoverCopy != null || importing) return
        // Capture the target at launch. The activity result never consults the pager.
        pendingCoverCopy = copyId
        try {
            picker.launch(arrayOf("image/*"))
        } catch (_: Exception) {
            pendingCoverCopy = null
            importError = true
        }
    }

    val opened = copies.firstOrNull { it.id == openCopyId }
    // Navigation is committed to an immutable copy id. Compose initializes a restored
    // reader at its settled state, instead of replaying a half-finished opening turn.
    val turn = updateTransition(targetState = opened != null, label = "book cover")
    val progress = turn.animateFloat(
        transitionSpec = { tween(durationMillis = if (targetState) 390 else 310, easing = FastOutSlowInEasing) },
        label = "book cover angle",
    ) { reading -> if (reading) 1f else 0f }
    val turning = turn.currentState != turn.targetState || turn.isRunning
    val shelfInput = opened == null && !turning
    val turningSemantics = if (turning) Modifier.clearAndSetSemantics {} else Modifier
    val surface = writePageSurfaceColor()

    Box(Modifier.fillMaxSize().clipToBounds()) {
        if (opened != null || turning) {
            // The real directory is revealed behind the original cover, not another
            // screenshot/bitmap. On return the pager still points at the same copy.
            val book = opened ?: current
            Box(Modifier.fillMaxSize().background(surface).then(turningSemantics)) {
                key(book.id) {
                    CreativeBookReader(store, book, interactive = !turning) { openCopyId = null }
                }
            }
        }
        if (opened == null || turning) {
            Column(Modifier.fillMaxSize().then(turningSemantics).testTag("creative.shelf")) {
                // Keep the application chrome level. Only the book itself turns.
                Row(
                    Modifier.fillMaxWidth()
                        .graphicsLayer { alpha = 1f - progress.value }
                        .background(surface).heightIn(min = 48.dp).padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OpenMenuButton { if (shelfInput) onOpenMenu() }
                    Text(current.name, Modifier.weight(1f).padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { if (shelfInput) selectCopy = true }) { Text("切换副本") }
                }
                // Prev/next swipes both belong to the bounded native pager, never the
                // drawer. Keep the page-wide touch target, including over an empty cover.
                Box(Modifier.fillMaxWidth().weight(1f).keepContentDrag().clipToBounds()) {
                    HorizontalPager(
                        state = pager,
                        userScrollEnabled = shelfInput && copies.size > 1,
                        modifier = Modifier.fillMaxSize().turnBookCover(progress),
                        key = { copies[it].id },
                    ) { index ->
                        val copy = copies[index]
                        val revision = imageRevision[copy.id] ?: 0
                        ShelfCover(copy, revision, lastCover,
                            transition = abs(pager.currentPage - index + pager.currentPageOffsetFraction).coerceIn(0f, 1f),
                            onRead = { bitmap ->
                                if (shelfInput && !pager.isScrollInProgress && pager.currentPage == index) {
                                    // Reuse the displayed image on the reverse turn when still
                                    // available, without pinning a decoded cover while reading.
                                    lastCover = bitmap?.let { CoverPreview(copy.id, revision, WeakReference(it)) }
                                    openCopyId = copy.id
                                }
                            }, onChoose = { if (shelfInput) chooseCover(copy.id) }, importing = importing)
                    }
                }
            }
        }
        if (turning) {
            // No second tap can open a chapter, launch the picker or hit the drawer
            // through the moving sheet; system Back can still reverse the transition.
            Box(Modifier.matchParentSize().keepContentDrag().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            })
        }
    }

    if (selectCopy) {
        AlertDialog(
            onDismissRequest = { selectCopy = false },
            title = { Text("选择副本") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                    items(copies, key = { it.id }) { copy ->
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                selectCopy = false
                                scope.launch { pager.animateScrollToPage(copies.indexOf(copy)) }
                            },
                        ) {
                            Text(copy.name, Modifier.weight(1f), color = if (copy.id == current.id)
                                MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                            if (copy.id == current.id) Text("当前", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { selectCopy = false }) { Text("关闭") } },
        )
    }
    if (importError) {
        AlertDialog(onDismissRequest = { importError = false },
            title = { Text("无法使用这张图片") },
            text = { Text("请尝试选择另一张本地图片。原有封面没有改变。") },
            confirmButton = { TextButton(onClick = { importError = false }) { Text("确定") } })
    }
}

/** Turn the front face to edge-on about its left-hand spine, without mirrored artwork. */
private fun Modifier.turnBookCover(progress: State<Float>): Modifier = this
    .graphicsLayer {
        val p = progress.value
        transformOrigin = TransformOrigin(0f, .5f)
        cameraDistance = (size.width * 5f).coerceAtLeast(1f)
        rotationY = -90f * p
    }
    .drawWithContent {
        drawContent()
        val p = progress.value
        if (p > 0f && p < 1f) {
            // Binding shade and a soft rim make the motion legible on a plain cover too.
            val lift = sin(PI * p).toFloat()
            drawRect(brush = Brush.horizontalGradient(
                0f to Color.Black.copy(alpha = lift * .22f),
                .35f to Color.Transparent,
                .86f to Color.Transparent,
                1f to Color.White.copy(alpha = lift * .16f),
            ))
        }
    }

private data class CoverPreview(val id: String, val revision: Int, val image: WeakReference<Bitmap>)

@Composable
private fun ShelfCover(
    copy: CreativeCopy,
    revision: Int,
    lastCover: CoverPreview?,
    transition: Float,
    onRead: (Bitmap?) -> Unit,
    onChoose: () -> Unit,
    importing: Boolean,
) {
    val app = LocalContext.current.applicationContext
    val cover by readShelf(app, copy.id, revision) { loadBookshelfCover(app, copy.id) }
    val bitmap = when (val result = cover) {
        is ShelfLoad.Ready -> result.value
        ShelfLoad.Pending -> lastCover?.takeIf { it.id == copy.id && it.revision == revision }?.image?.get()
        ShelfLoad.Failed -> null
    }
    Box(
        Modifier.fillMaxSize()
            .background(lerp(writePageSurfaceColor(), MaterialTheme.colorScheme.primary, transition * .075f))
            .testTag("creative.shelf.cover")
            .semantics { contentDescription = "${copy.name} 封面" }
            .combinedClickable(
                onClickLabel = "阅读此副本",
                onClick = { onRead(bitmap) },
                onLongClickLabel = "更换本地封面",
                onLongClick = onChoose,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap = bitmap.asImageBitmap(), contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else if (cover !is ShelfLoad.Pending) {
            IconButton(onClick = onChoose, enabled = !importing,
                modifier = Modifier.size(56.dp).testTag("creative.shelf.add-cover")
                    .semantics { contentDescription = "添加${copy.name}的封面图片" }) {
                Text("+", fontSize = 32.sp, fontWeight = FontWeight.Light,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun CreativeBookReader(store: CreativeStore, copy: CreativeCopy, interactive: Boolean, onClose: () -> Unit) {
    var chapterId by rememberSaveable(copy.id) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val loaded by readShelf(store, copy.id, retry) { store.threads(copy.id) }

    fun back() {
        if (chapterId != null) chapterId = null else onClose()
    }
    BackHandler(enabled = !LocalWriteDrawerIsOpen.current, onBack = ::back)
    Column(Modifier.fillMaxSize().keepContentDrag().testTag("creative.shelf.reader")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (interactive) back() }) { Text("返回") }
            Text(copy.name, Modifier.weight(1f).padding(horizontal = 4.dp),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (chapterId != null) TextButton(onClick = { if (interactive) chapterId = null }) { Text("目录") }
        }
        when (val result = loaded) {
            ShelfLoad.Pending -> ShelfStatus("正在读取目录")
            ShelfLoad.Failed -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                TextButton(onClick = { if (interactive) retry++ }) { Text("无法读取目录，点击重试") }
            }
            is ShelfLoad.Ready -> {
                val chapters = result.value
                val index = chapters.indexOfFirst { it.id == chapterId }
                if (index < 0) {
                    if (chapters.isEmpty()) ShelfStatus("这个副本还没有章节")
                    else LazyColumn(Modifier.fillMaxSize()) {
                        items(chapters, key = { it.id }) { chapter ->
                            TextButton(onClick = { if (interactive) chapterId = chapter.id },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                                Text(chapter.title, Modifier.weight(1f),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    style = MaterialTheme.typography.bodyLarge)
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 20.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
                        }
                    }
                } else {
                    val selected = chapters[index]
                    // A chapter's own key discards old query data and scroll position before
                    // opening the next chapter, so another chapter never flashes its text.
                    key(copy.id, selected.id) {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            CreativeChapterText(store, copy.id, selected)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { chapterId = chapters[index - 1].id }, enabled = index > 0) { Text("上一章") }
                        TextButton(onClick = { chapterId = chapters[index + 1].id }, enabled = index + 1 < chapters.size) { Text("下一章") }
                    }
                }
            }
        }
    }
}

@Composable
private fun CreativeChapterText(store: CreativeStore, copy: String, chapter: AiThread) {
    var retry by remember { mutableIntStateOf(0) }
    val loaded by readShelf(store, copy, chapter.id, retry) {
        // history() constrains BOTH ids and orders by message id. Include any persisted
        // interrupted text the creative page itself displays, not transient drafts or state.
        val rows = store.history(copy, chapter.id)
        withContext(Dispatchers.Default) {
            rows.mapNotNull { message ->
                when (message.role) {
                    "user" -> message
                    "assistant" -> {
                        // Old persisted replies can still contain the app's reserved state
                        // envelope. Reuse its parser rather than deleting arbitrary JSON.
                        // Plain story text is kept verbatim; original rows stay untouched.
                        val prose = try {
                            val parser = QuickNarrativeOutput(legacy = true)
                            buildString {
                                for (start in message.text.indices step 8192) {
                                    append(parser.accept(message.text.substring(start, minOf(start + 8192, message.text.length))))
                                }
                                append(parser.finish(interrupted = !message.complete))
                            }
                        } catch (_: com.example.ourworld.core.data.ApiError) {
                            "［此条旧版回复的协议格式无法完整读取］"
                        }
                        message.copy(text = prose).takeUnless { prose.isBlank() && message.text.isNotBlank() }
                    }
                    else -> null
                }
            }
        }
    }
    when (val result = loaded) {
        ShelfLoad.Pending -> ShelfStatus("正在读取正文")
        ShelfLoad.Failed -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            TextButton(onClick = { retry++ }) { Text("无法读取正文，点击重试") }
        }
        is ShelfLoad.Ready -> LazyColumn(
            Modifier.fillMaxSize().testTag("creative.shelf.chapter"),
            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item {
                Text(chapter.title, style = MaterialTheme.typography.headlineSmall)
            }
            if (result.value.isEmpty()) {
                item { Text("本章还没有正文", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(result.value) { message ->
                ReadingMessage(message)
            }
        }
    }
}

@Composable
private fun ReadingMessage(message: AiMessage) {
    val bodyStyle = writeBodyStyle(MaterialTheme.typography.bodyLarge.copy(lineHeight = 28.sp))
    if (message.role == "user") {
        val fields = message.creativeBubbleFields()
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (fields.isEmpty()) {
                Text("我的输入", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(message.text, style = bodyStyle)
            } else {
                // This is the exact existing creative-page decoder, including escaped delimiters.
                fields.forEach { field ->
                    Text(field.title, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(field.text, style = bodyStyle)
                }
            }
        }
    } else {
        Text(message.text, style = bodyStyle)
    }
}

@Composable
private fun ShelfStatus(message: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
