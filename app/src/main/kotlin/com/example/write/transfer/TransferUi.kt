package com.example.write.transfer

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.write.workspace.Book
import com.example.write.workspace.BookSnapshot
import com.example.write.workspace.WorkspaceStore
import java.io.IOException
import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Each grant is scoped to just the chosen document. No storage permission or permanent grant. */
private fun documentIntent(action: String, mime: String, title: String? = null): Intent =
    Intent(action).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = mime
        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        if (title != null) putExtra(Intent.EXTRA_TITLE, title)
    }

private fun ContentResolver.openBook(uri: Uri, legacy: Boolean): BookSnapshot {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "请选择本机文档" }
    val fields = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    val name = query(uri, fields, null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val size = cursor.getColumnIndex(OpenableColumns.SIZE)
        if (size >= 0 && !cursor.isNull(size)) {
            require(cursor.getLong(size) <= 32L * 1024 * 1024) { "文件不能超过 32 MiB" }
        }
        cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(cursor::getString)
    }.orEmpty()
    return openInputStream(uri)?.use { BookDocuments.read(it, name, legacy) } ?: throw IOException()
}

private fun Exception.describe(): String = when (this) {
    is CancellationException -> throw this
    is CharacterCodingException -> "文本编码不兼容，请保存为 UTF-8 后再试。"
    is IllegalArgumentException -> message?.take(100) ?: "文档格式不支持。"
    is SecurityException -> "没有访问此文档的权限，请重新选择。"
    is IOException -> "文档读写未完成，请检查本机存储空间和文件权限。"
    else -> "操作未完成，请检查文档和可用空间后再试。"
}

@Composable
private fun TransferStatus(busy: Boolean, notice: String?, onClose: () -> Unit) {
    if (busy || notice != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) onClose() },
            title = { Text(if (busy) "正在处理作品" else "本地文件") },
            text = { if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()) else Text(notice.orEmpty()) },
            confirmButton = { if (!busy) TextButton(onClick = onClose) { Text("知道了") } },
        )
    }
}

@Composable
fun ImportBookButton(
    store: WorkspaceStore,
    onImported: (Long) -> Unit,
    button: @Composable (enabled: Boolean, pick: () -> Unit) -> Unit = { enabled, pick ->
        OutlinedButton(onClick = pick, enabled = enabled) { Text("导入") }
    },
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableStateOf<Uri?>(null) }
    var preview by remember { mutableStateOf<BookSnapshot?>(null) }

    fun read(uri: Uri, legacy: Boolean = false) {
        if (busy) return
        busy = true
        retry = null
        scope.launch {
            try {
                preview = withContext(Dispatchers.IO) { resolver.openBook(uri, legacy) }
            } catch (error: Exception) {
                if (error is CharacterCodingException && !legacy) retry = uri
                else notice = error.describe()
            } finally {
                busy = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) result.data?.data?.let { read(it) }
    }
    // 书库与备份页共用文件选择、预览和确认流程，仅入口外观不同。
    button(!busy) {
        try {
            picker.launch(documentIntent(Intent.ACTION_OPEN_DOCUMENT, "*/*"))
        } catch (error: Exception) {
            notice = error.describe()
        }
    }

    retry?.let { uri ->
        AlertDialog(
            onDismissRequest = { retry = null },
            title = { Text("试试中文旧编码？") },
            text = { Text("无法按 UTF-8 读取。可用 GB18030 重新预览，不会修改原文件。") },
            confirmButton = { TextButton(onClick = { read(uri, true) }) { Text("重新读取") } },
            dismissButton = { TextButton(onClick = { retry = null }) { Text("取消") } },
        )
    }

    preview?.let { book ->
        val chapters = book.volumes.sumOf { it.chapters.size }
        val sample = book.volumes.asSequence().flatMap { it.chapters.asSequence() }
            .firstOrNull { it.body.isNotBlank() }?.body?.take(150)
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(book.volumes.size.toString() + " 卷 · $chapters 章")
                    if (sample != null) Text(sample, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    Text("将作为新作品加入书库，不覆盖同名作品。", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (busy) return@Button
                    busy = true
                    preview = null
                    scope.launch {
                        val id = try {
                            withContext(Dispatchers.IO) { store.importBook(book) }
                        } catch (error: Exception) {
                            notice = error.describe()
                            return@launch
                        } finally {
                            busy = false
                        }
                        onImported(id)
                    }
                }) { Text("加入书库") }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text("取消") } },
        )
    }
    TransferStatus(busy, notice) { notice = null }
}

@Composable
fun ExportBookButton(store: WorkspaceStore, bookId: Long, modifier: Modifier = Modifier) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var title by remember(bookId) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    fun write(uri: Uri, archive: Boolean) {
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "请选择本机存储位置" }
                    val book = store.exportBook(bookId)
                    val output = resolver.openOutputStream(uri, "wt") ?: throw IOException()
                    output.buffered().use {
                        if (archive) BookArchive.write(book, it) else BookDocuments.writeText(book, it)
                    }
                }
                notice = if (archive) "已保存作品备份，可用「导入」恢复为新书。" else "已保存 UTF-8 正文。"
            } catch (error: Exception) {
                notice = error.describe() + "\n导出未完成，请勿使用本次生成的文件。"
            } finally {
                busy = false
            }
        }
    }

    val archivePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) it.data?.data?.let { uri -> write(uri, true) }
    }
    val textPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) it.data?.data?.let { uri -> write(uri, false) }
    }
    OutlinedButton(
        onClick = {
            busy = true
            scope.launch {
                try {
                    title = withContext(Dispatchers.IO) { checkNotNull(store.book(bookId)).title }
                } catch (error: Exception) {
                    notice = error.describe()
                } finally {
                    busy = false
                }
            }
        },
        modifier = modifier,
        enabled = !busy,
    ) { Text("导出") }

    title?.let { name ->
        fun choose(archive: Boolean) {
            title = null
            val filename = BookDocuments.suggestedName(name) + if (archive) ".wbook" else ".txt"
            val mime = if (archive) "application/octet-stream" else "text/plain"
            try {
                val picker = if (archive) archivePicker else textPicker
                picker.launch(documentIntent(Intent.ACTION_CREATE_DOCUMENT, mime, filename))
            } catch (error: Exception) {
                notice = error.describe()
            }
        }
        AlertDialog(
            onDismissRequest = { title = null },
            title = { Text("导出《$name》", maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Text("作品备份含卷章、正文、提纲、完稿标记和待采纳草稿，不含历史版本、AI 对话与角色、阅读记录。\n\nTXT 只导出书名、作者、目录标题与正文。两种文件均未加密，请妥善保管。")
            },
            confirmButton = { Button(onClick = { choose(true) }) { Text("作品备份") } },
            dismissButton = { TextButton(onClick = { choose(false) }) { Text("正文 TXT") } },
        )
    }
    TransferStatus(busy, notice) { notice = null }
}

@Composable
fun BackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { WorkspaceStore(context) }
    var books by remember { mutableStateOf<List<Book>?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(store, refresh) {
        try {
            books = withContext(Dispatchers.IO) { store.books() }
        } catch (error: Exception) {
            status = error.describe()
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("返回") }
            Text("作品备份", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            ImportBookButton(store, onImported = {
                refresh++
                status = "已作为独立作品加入书库"
            })
        }
        LazyColumn(
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    "选择本机 TXT、Markdown 或 .wbook 文件导入。恢复时会新建一本书，不会替换原作。每份备份对应一本书，不是整个应用的备份。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (status != null) item { Text(status.orEmpty(), color = MaterialTheme.colorScheme.primary) }
            if (books == null && status == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (books?.isEmpty() == true) item { Text("还没有作品，可以先导入本地文稿。") }
            items(books.orEmpty(), key = { it.id }) { book ->
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(book.chapterCount.toString() + " 章 · " + book.wordCount + " 字",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    ExportBookButton(store, book.id)
                }
            }
        }
    }
}
