package eu.kanade.tachiyomi.ui.browse.source.globalsearch

/**
 * SY-specific file
 *
 * Monotonic generation for global searches. A superseded search may still be
 * flushing buffered results when its replacement starts; only the current
 * generation may write into the shared state.
 */
class SearchGeneration {
    @Volatile
    private var current = 0

    fun next(): Int = ++current

    fun isCurrent(generation: Int): Boolean = generation == current
}
