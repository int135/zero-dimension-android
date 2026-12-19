package com.example.write.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

@Composable
internal fun ContentsDialog(
    title: String,
    plan: ReadingPlan,
    current: Int,
    pins: Set<Pin>,
    onDismiss: () -> Unit,
    onRemove: (Pin) -> Unit,
    onSelect: (ReadingSpot) -> Unit,
) {
    var bookmarks by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val chapters = plan.sections
    val entries = remember(bookmarks, pins, query, plan) {
        val term = query.trim()
        val all = if (bookmarks) {
            pins.mapNotNull { pin -> plan.indexOf(pin.chapter)?.let { ReadingSpot(pin.chapter, it, pin.start) } }
                .sortedWith(compareBy<ReadingSpot> { it.ordinal }.thenBy { it.start })
        } else {
            chapters.mapIndexed { i, part -> ReadingSpot(part.id, i) }
        }
        all.filter { (id, i) ->
            val part = chapters[i]
            id == part.id && (part.title.contains(term, true) || part.volume.contains(term, true))
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.fillMaxWidth().heightIn(max = 600.dp).padding(horizontal = 18.dp, vertical = 12.dp)) {
                Text("章节目录", style = MaterialTheme.typography.titleLarge)
                Text(title, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(!bookmarks, { bookmarks = false }, { Text("章节 " + chapters.size) })
                    FilterChip(bookmarks, { bookmarks = true }, { Text("书签 " + pins.size) })
                }
                OutlinedTextField(query, { query = it.take(256) }, Modifier.fillMaxWidth(),
                    singleLine = true, placeholder = { Text("搜索卷名或章节") })
                if (entries.isEmpty()) {
                    Text(if (bookmarks && pins.isEmpty()) "轻触阅读页的「标记」，收藏当前段落。" else "没有匹配的章节",
                        Modifier.padding(vertical = 18.dp))
                } else {
                    key(query, bookmarks) {
                        val list = rememberLazyListState(
                            initialFirstVisibleItemIndex = if (query.isBlank() && !bookmarks) current else 0,
                        )
                        LazyColumn(Modifier.weight(1f, fill = false), state = list, contentPadding = PaddingValues(vertical = 8.dp)) {
                            items(entries, key = { it.chapter.toString() + ":" + it.start }) { spot ->
                                val chapter = chapters[spot.ordinal]
                                val active = spot.ordinal == current
                                Surface(
                                    color = if (active) MaterialTheme.colorScheme.primary.copy(alpha = .10f) else MaterialTheme.colorScheme.surface,
                                    shape = MaterialTheme.shapes.medium,
                                ) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f).clickable { onSelect(spot) }.padding(10.dp)) {
                                            Text(chapter.volume, style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(chapter.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            if (bookmarks) Text(
                                                if (spot.start < 0) "章节开头" else "正文第 " + (spot.start + 1) + " 字附近",
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                        }
                                        if (bookmarks) {
                                            TextButton({ onRemove(Pin(spot.chapter, spot.start)) }) { Text("移除") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                TextButton(onDismiss, Modifier.align(Alignment.End)) { Text("完成") }
            }
        }
    }
}

@Composable
internal fun StyleDialog(style: ReaderStyle, change: (ReaderStyle) -> Unit, dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("阅读样式") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text("半窗山色，一纸清风。\n轻点正文可收起工具栏。",
                    Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurface,
                    fontFamily = if (style.serif) FontFamily.Serif else FontFamily.SansSerif,
                    fontSize = style.size.sp, lineHeight = (style.size * style.leading / 10f).sp)
                Adjust("字号", style.size.toString(), style.size, 14..32) { change(style.copy(size = it)) }
                Adjust("行距", (style.leading / 10f).toString(), style.leading, 13..23) { change(style.copy(leading = it)) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    listOf("白昼", "暖纸", "夜间").forEachIndexed { i, text ->
                        FilterChip(style.paper == i, { change(style.copy(paper = i)) }, { Text(text) })
                    }
                }
                Row(Modifier.fillMaxWidth().clickable { change(style.copy(serif = !style.serif)) },
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("衬线字体", Modifier.weight(1f))
                    Switch(checked = style.serif, onCheckedChange = { change(style.copy(serif = it)) })
                }
            }
        },
        confirmButton = { TextButton(dismiss) { Text("完成") } },
        dismissButton = { TextButton({ change(ReaderStyle(paper = style.paper)) }) { Text("重置排版") } },
    )
}

@Composable
private fun Adjust(label: String, text: String, value: Int, range: IntRange, update: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        TextButton({ update(value - 1) }, enabled = value > range.first) { Text("－") }
        Text(text)
        TextButton({ update(value + 1) }, enabled = value < range.last) { Text("＋") }
    }
}
