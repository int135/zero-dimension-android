package com.example.write

import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import kotlinx.coroutines.CompletableDeferred

// Android renders its floating toolbar outside the Compose semantics tree. Capture
// exactly the entries requested by the real field after a real long-press gesture.
internal class ToolbarProbe : TextContextMenuProvider {
    @Volatile var provider: TextContextMenuDataProvider? = null
    private var dismiss: CompletableDeferred<Unit>? = null
    override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
        val done = CompletableDeferred<Unit>()
        provider = dataProvider
        dismiss = done
        try { done.await() } finally { if (dismiss === done) { dismiss = null; provider = null } }
    }
    fun entries() = requireNotNull(provider).data().components.filterIsInstance<TextContextMenuItem>()
    // 模拟修改选区会关闭系统工具栏。先取得长按时实际创建的操作，再验证执行时读取最新选区。
    fun command(label: String): () -> Unit {
        val item = entries().single { it.label == label }
        val session = dismiss
        return { item.onClick.invoke(object : TextContextMenuSession { override fun close() { session?.complete(Unit) } }) }
    }
    fun choose(label: String) = command(label).invoke()
}
