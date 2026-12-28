package eu.kanade.tachiyomi.data.download

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

/**
 * This class is used to persist active downloads across application restarts.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadStore(
    context: Context,
    private val sourceManager: SourceManager,
    private val json: Json,
    private val getManga: GetManga,
    private val getChapter: GetChapter,
) {

    /**
     * Preference file where active downloads are stored.
     */
    private val preferences by lazy { context.getSharedPreferences("active_downloads", Context.MODE_PRIVATE) }

    /**
     * Counter used to keep the queue order.
     */
    // Seeded from the stored queue so order values stay monotonic across
    // process restarts instead of colliding with restored entries.
    private var counter: Int? = null

    private fun nextOrder(): Int {
        val current = counter ?: preferences.all.values
            .mapNotNull { (it as? String)?.let(::deserialize)?.order }
            .maxOrNull()?.plus(1) ?: 0
        counter = current + 1
        return current
    }

    /**
     * Adds a list of downloads to the store.
     *
     * @param downloads the list of downloads to add.
     */
    fun addAll(downloads: List<Download>) {
        preferences.edit(commit = true) {
            downloads.forEach { putString(getKey(it), serialize(it)) }
        }
    }

    /**
     * Removes a download from the store.
     *
     * @param download the download to remove.
     */
    fun remove(download: Download) {
        preferences.edit(commit = true) {
            remove(getKey(download))
        }
    }

    /**
     * Removes a list of downloads from the store.
     *
     * @param downloads the download to remove.
     */
    fun removeAll(downloads: List<Download>) {
        preferences.edit(commit = true) {
            downloads.forEach { remove(getKey(it)) }
        }
    }

    /**
     * Removes all the downloads from the store.
     */
    fun clear() {
        preferences.edit(commit = true) {
            clear()
        }
    }

    /**
     * Returns the preference's key for the given download.
     *
     * @param download the download.
     */
    private fun getKey(download: Download): String {
        return download.chapter.id.toString()
    }

    /**
     * Returns the list of downloads to restore. It should be called in a background thread.
     */
    suspend fun restore(): List<Download> {
        val unrestorableKeys = mutableListOf<String>()
        val entries = preferences.all.entries
            .mapNotNull { (key, value) ->
                val obj = (value as? String)?.let { deserialize(it) }
                if (obj == null) unrestorableKeys.add(key)
                obj?.let { key to it }
            }
            .sortedBy { it.second.order }

        val downloads = mutableListOf<Download>()
        if (entries.isNotEmpty()) {
            val cachedManga = mutableMapOf<Long, Manga?>()
            for ((key, obj) in entries) {
                val (mangaId, chapterId) = obj
                val manga = cachedManga.getOrPut(mangaId) {
                    getManga.await(mangaId)
                }
                val source = manga?.let { sourceManager.get(it.source) as? HttpSource }
                val chapter = if (manga != null && source != null) getChapter.await(chapterId) else null
                if (manga == null || source == null || chapter == null) {
                    unrestorableKeys.add(key)
                } else {
                    downloads.add(Download(source, manga, chapter))
                }
            }
        }

        // Restored entries stay in the store until they leave the queue:
        // clearing here lost the whole queue when the process was killed
        // before the caller re-added them. Only entries that can never be
        // restored (manga/chapter/source gone) are dropped.
        if (unrestorableKeys.isNotEmpty()) {
            preferences.edit(commit = true) {
                unrestorableKeys.forEach { remove(it) }
            }
        }
        return downloads
    }

    /**
     * Converts a download to a string.
     *
     * @param download the download to serialize.
     */
    private fun serialize(download: Download): String {
        val obj = DownloadObject(download.manga.id, download.chapter.id, nextOrder())
        return json.encodeToString(obj)
    }

    /**
     * Restore a download from a string.
     *
     * @param string the download as string.
     */
    private fun deserialize(string: String): DownloadObject? {
        return try {
            json.decodeFromString<DownloadObject>(string)
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * Class used for download serialization
 *
 * @param mangaId the id of the manga.
 * @param chapterId the id of the chapter.
 * @param order the order of the download in the queue.
 */
@Serializable
private data class DownloadObject(val mangaId: Long, val chapterId: Long, val order: Int)
