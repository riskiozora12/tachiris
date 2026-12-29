package eu.kanade.tachiyomi.ui.download

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import tachiyomi.domain.manga.interactor.GetMergedManga
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class)
class DownloadQueueViewModel(
    private val downloadManager: DownloadManager,
    private val getMergedManga: GetMergedManga,
) : ViewModel() {

    // UND-17-06: operations use the raw queue order; grouping into source
    // sections for display must not reorder A1,B2,A3,B4 into A1,A3,B2,B4.
    private val rawQueue: List<Download>
        get() = downloadManager.queueState.value

    private suspend fun seriesMangaIds(download: Download): Set<Long> {
        // UND-17-07: merged series = all constituent manga ids
        val merged = getMergedManga.awaitByMergeId().values
            .firstOrNull { entries -> entries.any { it.id == download.manga.id } }
            ?.mapTo(mutableSetOf()) { it.id }
        return merged ?: setOf(download.manga.id)
    }

    val state: StateFlow<List<DownloadQueueSection>> = downloadManager.queueState
        .map { downloads ->
            downloads
                .groupBy { it.source.id }
                .map { (id, downloads) -> DownloadQueueSection(id, downloads.first().source.name, downloads) }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), emptyList())

    val isDownloaderRunning = downloadManager.isDownloaderRunning
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), false)

    fun startDownloads() {
        downloadManager.startDownloads(force = true)
    }

    fun retry(download: Download) {
        viewModelScope.launch { downloadManager.startDownloadNow(download.chapter.id) }
    }

    fun pauseDownloads() {
        viewModelScope.launch { downloadManager.pauseDownloads() }
    }

    fun clearQueue() {
        viewModelScope.launch { downloadManager.clearQueue() }
    }

    fun reorder(downloads: List<Download>) {
        viewModelScope.launch { downloadManager.reorderQueue(downloads) }
    }

    fun cancel(downloads: List<Download>) {
        viewModelScope.launch { downloadManager.cancelQueuedDownloads(downloads) }
    }

    /**
     * Moves [download] to the top or bottom of the whole queue, so it can
     * actually start next even when its source section was beyond the
     * parallel-source limit.
     */
    fun move(download: Download, toTop: Boolean) {
        val queue = rawQueue
        val others = queue - download
        reorder(if (toTop) listOf(download) + others else others + download)
    }

    /**
     * Moves all the downloads of the manga of [download] to the top or bottom of the queue.
     */
    fun moveSeries(download: Download, toTop: Boolean) {
        viewModelScope.launch {
            val ids = seriesMangaIds(download)
            val (selectedSeries, otherSeries) = rawQueue.partition { it.manga.id in ids }
            reorder(if (toTop) selectedSeries + otherSeries else otherSeries + selectedSeries)
        }
    }

    fun cancelSeries(download: Download) {
        viewModelScope.launch {
            val ids = seriesMangaIds(download)
            val allDownloadsForSeries = rawQueue.filter { it.manga.id in ids }
            if (allDownloadsForSeries.isNotEmpty()) {
                cancel(allDownloadsForSeries)
            }
        }
    }

    /**
     * Sorts the downloads of every section by [selector].
     */
    fun <R : Comparable<R>> reorderQueue(selector: (Download) -> R?, reverse: Boolean = false) {
        // Sort within each source's slots in the raw queue, preserving interleaving
        val queue = rawQueue
        val sortedBySource = queue.groupBy { it.source.id }
            .mapValues { (_, downloads) ->
                downloads.sortedBy(selector).let { if (reverse) it.reversed() else it }.iterator()
            }
        reorder(queue.map { sortedBySource.getValue(it.source.id).next() })
    }
}

/**
 * Downloads of the queue from one source.
 */
@Immutable
data class DownloadQueueSection(
    val id: Long,
    val name: String,
    val downloads: List<Download>,
)
