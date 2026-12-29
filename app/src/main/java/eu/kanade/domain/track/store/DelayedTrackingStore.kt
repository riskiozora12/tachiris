package eu.kanade.domain.track.store

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

@Inject
@SingleIn(AppScope::class)
class DelayedTrackingStore(context: Context) {

    /**
     * Preference file where queued tracking updates are stored.
     */
    private val preferences by lazy { context.getSharedPreferences("tracking_queue", Context.MODE_PRIVATE) }

    // P19-106: add/remove must be atomic, otherwise concurrent chapter
    // updates can leave a smaller chapter queued over a larger one.
    private val lock = Any()

    fun add(trackId: Long, lastChapterRead: Double) {
        synchronized(lock) {
            val previousLastChapterRead = preferences.getFloat(trackId.toString(), 0f)
            if (lastChapterRead > previousLastChapterRead) {
                logcat(LogPriority.DEBUG) { "Queuing track item: $trackId, last chapter read: $lastChapterRead" }
                preferences.edit {
                    putFloat(trackId.toString(), lastChapterRead.toFloat())
                }
            }
        }
    }

    fun remove(trackId: Long) {
        synchronized(lock) {
            preferences.edit {
                remove(trackId.toString())
            }
        }
    }

    fun getItems(): List<DelayedTrackingItem> {
        // D19-2: one corrupt/foreign entry must not poison the whole queue.
        val corruptKeys = mutableListOf<String>()
        val items = preferences.all.mapNotNull { entry ->
            val trackId = entry.key.toLongOrNull()
            val lastChapterRead = (entry.value as? Number)?.toFloat()
                ?: entry.value?.toString()?.toFloatOrNull()
            if (trackId == null || lastChapterRead == null) {
                corruptKeys += entry.key
                null
            } else {
                DelayedTrackingItem(trackId = trackId, lastChapterRead = lastChapterRead)
            }
        }
        if (corruptKeys.isNotEmpty()) {
            synchronized(lock) {
                preferences.edit { corruptKeys.forEach { remove(it) } }
            }
        }
        return items
    }

    data class DelayedTrackingItem(
        val trackId: Long,
        val lastChapterRead: Float,
    )
}
