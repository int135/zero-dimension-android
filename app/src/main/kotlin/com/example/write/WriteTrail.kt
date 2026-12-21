package com.example.write

/** Only opaque row IDs are retained in the Android saved-state bundle, never manuscripts. */
internal enum class Page { SHELF, EDIT, READ, CONTACTS, STUDIO, WORLD, NOVEL, CREATIVE_CONFIG, WORLD_CONFIG, STYLE_CONFIG, SETTINGS, TRANSFER }

// 旧任务栈中的 CREATIVE_CONFIG 直接回到角色页，保留原有返回路径。
internal val configPages = listOf(Page.CREATIVE_CONFIG, Page.WORLD_CONFIG, Page.STYLE_CONFIG)
internal val creativePages = listOf(Page.CONTACTS, Page.STUDIO, Page.WORLD)

internal data class Route(val page: Page, val book: Long = 0L, val chapter: Long? = null) {
    init {
        if (page == Page.READ || page == Page.EDIT) require(book > 0)
        require(chapter == null || chapter > 0)
    }

    fun encode() = listOf(page.name, book, chapter ?: 0L).joinToString(":")

    companion object {
        fun decode(value: String): Route {
            val (tag, book, chapter) = value.split(':')
            return Route(Page.valueOf(tag), book.toLong(), chapter.toLong().takeIf { it != 0L })
        }
    }
}

/**
 * A bounded history: switching between reading and editing takes you to the current
 * chapter instead of accumulating dozens of stale pages and duplicate Back presses.
 */
internal class WriteTrail private constructor(private val history: List<Route>) {
    constructor() : this(listOf(launchHome))

    val current: Route get() = history.last()
    val hasParent: Boolean get() = history.size > 1

    fun back() = if (hasParent) WriteTrail(history.dropLast(1)) else this
    fun save() = history.map(Route::encode)

    // The peer tabs share one workspace. Keep a chapter-bound editor as its anchor
    // rather than dropping its copy binding or stacking a long history of sibling visits.
    fun creativePeer(next: Page): WriteTrail {
        if (current.page !in creativePages || next !in creativePages || next == current.page) return this
        // The launcher studio is also the root; a chapter-bound studio is a distinct editor.
        val tools = history.drop(1)
        val anchor = tools.lastOrNull { it.page == Page.STUDIO }
        if (next == Page.STUDIO && anchor == null) return WriteTrail()
        val parents = listOf(launchHome) + tools.filterNot { it.page in creativePages } + listOfNotNull(anchor)
        return WriteTrail(if (next == Page.STUDIO) parents else parents + Route(next))
    }

    fun open(next: Route): WriteTrail {
        if (next == launchHome) return WriteTrail()
        if (next == Route(Page.SHELF)) return WriteTrail(listOf(launchHome, next))
        val origin = current
        val trackChapter = (origin.page == Page.EDIT || origin.page == Page.READ) &&
            origin.book == next.book && next.chapter != null
        val paths = if (trackChapter) {
            history.dropLast(1) + origin.copy(chapter = next.chapter)
        } else history
        val existing = paths.indexOfLast { it != launchHome && it.page == next.page }
        return if (existing < 0) WriteTrail(paths + next) else WriteTrail(paths.take(existing) + next)
    }

    companion object {
        private val launchHome = Route(Page.STUDIO)

        fun restore(entries: List<String>): WriteTrail = runCatching {
            // Upgrade from the removed standalone translation page without discarding other routes.
            val stack = entries.filterNot { it.substringBefore(':') == "TRANSLATION" }.map(Route::decode)
            if (stack.first() == Route(Page.SHELF)) {
                // Legacy saved task: preserve its visible page, chapter binding and restoration path.
                require(stack.distinctBy { it.page }.size == stack.size)
                stack.fold(WriteTrail()) { trail, route -> trail.open(route) }
            } else {
                require(stack.first() == launchHome)
                val visits = stack.drop(1)
                require(launchHome !in visits && visits.distinctBy { it.page }.size == visits.size)
                WriteTrail(stack)
            }
        }.getOrElse { WriteTrail() }
    }
}
