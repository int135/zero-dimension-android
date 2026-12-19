package com.example.write.workspace

internal data class ManuscriptText(val body: String, val outline: String, val finished: Boolean) {
    constructor(chapter: Chapter) : this(chapter.body, chapter.outline, chapter.finished)
}

/**
 * All writes for a single editor go through one monitor. Debounced callbacks carry no text:
 * a callback which wakes late always reads the latest immutable buffer, never an old one.
 * A final pause or Back flush can therefore safely race an in-flight background save.
 */
internal class EditingSession(
    initial: Chapter,
    private val save: (Long, ManuscriptText, Boolean) -> Chapter,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    @Volatile private var persisted = initial
    @Volatile private var buffer = ManuscriptText(initial)
    @Volatile private var checkpointAt: Long? = null
    @Volatile private var lastSave = clock()

    fun type(text: ManuscriptText) {
        buffer = text
    }

    fun delayMillis(): Long = (lastSave + 4000L - clock()).coerceIn(0L, 700L)

    @Synchronized
    fun flush(): Chapter {
        val text = buffer
        if (text == ManuscriptText(persisted)) return persisted
        val now = clock()
        val checkpoint = checkpointAt?.let { now - it >= 180_000 } ?: true
        val result = save(persisted.revision, text, checkpoint)
        if (checkpoint) checkpointAt = now
        persisted = result
        lastSave = now
        return result
    }

    /** Called while typing is locked (accepting a draft / restoring a version). */
    @Synchronized
    fun transform(update: (Chapter) -> Chapter): Chapter {
        val current = flush()
        val result = update(current)
        check(current.id == result.id)
        persisted = result
        buffer = ManuscriptText(result)
        checkpointAt = null
        lastSave = clock()
        return result
    }
}
