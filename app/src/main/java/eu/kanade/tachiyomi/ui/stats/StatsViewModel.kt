package eu.kanade.tachiyomi.ui.stats

import androidx.compose.ui.util.fastDistinctBy
import androidx.compose.ui.util.fastFilter
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.core.util.fastCountNot
import eu.kanade.presentation.more.stats.StatsScreenState
import eu.kanade.presentation.more.stats.data.StatsData
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import tachiyomi.domain.history.interactor.GetTotalReadDuration
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_HAS_UNREAD
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_COMPLETED
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_READ
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetReadMangaNotInLibraryView
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.track.interactor.GetTracksPerManga
import tachiyomi.domain.track.model.Track
import tachiyomi.source.local.isLocal

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class StatsViewModel(
    private val downloadManager: DownloadManager,
    private val getLibraryManga: GetLibraryManga,
    private val getTotalReadDuration: GetTotalReadDuration,
    private val getTracksPerManga: GetTracksPerManga,
    private val preferences: LibraryPreferences,
    private val trackerManager: TrackerManager,
    // SY -->
    private val getReadMangaNotInLibraryView: GetReadMangaNotInLibraryView,
    private val mangaMergeRepository: tachiyomi.domain.manga.repository.MangaMergeRepository,
    // SY <--
) : ViewModel() {

    val state: StateFlow<StatsScreenState>
        field = MutableStateFlow<StatsScreenState>(StatsScreenState.Loading)

    private val loggedInTrackers by lazy { trackerManager.loggedInTrackers() }

    // SY -->
    private val _allRead = MutableStateFlow(false)
    val allRead = _allRead.asStateFlow()
    // SY <--

    init {
        // SY -->
        // D18-6: refresh when download cache becomes ready/changes.
        combine(_allRead, downloadManager.downloadChanges.onStart { emit(Unit) }) { allRead, _ -> allRead }
            .onEach { allRead ->
                state.update { StatsScreenState.Loading }
                val libraryManga = getLibraryManga.await() + if (allRead) {
                    getReadMangaNotInLibraryView.await()
                } else {
                    emptyList()
                }
                // SY <--

                val distinctLibraryManga = libraryManga.fastDistinctBy { it.id }

                val mangaTrackMap = getMangaTrackMap(distinctLibraryManga)
                val scoredMangaTrackerMap = getScoredMangaTrackMap(mangaTrackMap)

                val meanScore = getTrackMeanScore(scoredMangaTrackerMap)

                val overviewStatData = StatsData.Overview(
                    libraryMangaCount = distinctLibraryManga.size,
                    completedMangaCount = distinctLibraryManga.count {
                        // D18-5: 0-chapter entries are not completed.
                        it.manga.status == MangaStatus.Completed && it.totalChapters > 0 && it.unreadCount == 0L
                    },
                    totalReadDuration = getTotalReadDuration.await(),
                )

                val titlesStatData = StatsData.Titles(
                    globalUpdateItemCount = getGlobalUpdateItemCount(libraryManga),
                    // D18-5: history counts as started; 0-chapter entries are not completed.
                    startedMangaCount = distinctLibraryManga.count { it.hasStarted || it.lastRead != null || (it.manga.status == MangaStatus.Completed && it.totalChapters > 0) },
                    localMangaCount = distinctLibraryManga.count { it.manga.isLocal() },
                )

                val chaptersStatData = StatsData.Chapters(
                    totalChapterCount = distinctLibraryManga.sumOf { it.totalChapters }.toInt(),
                    readChapterCount = distinctLibraryManga.sumOf { it.readCount }.toInt(),
                    downloadCount = downloadManager.getDownloadCount().toInt(),
                )

                val trackersStatData = StatsData.Trackers(
                    trackedTitleCount = mangaTrackMap.count { (_, tracks) ->
                        tracks.any { track ->
                            // MDList auto-creates UNFOLLOWED rows; they aren't tracking.
                            !(
                                track.trackerId == TrackerManager.MDLIST &&
                                    track.status == exh.md.utils.FollowStatus.UNFOLLOWED.long
                                )
                        }
                    },
                    meanScore = meanScore,
                    trackerCount = loggedInTrackers.size,
                )

                state.update {
                    StatsScreenState.Success(
                        overview = overviewStatData,
                        titles = titlesStatData,
                        chapters = chaptersStatData,
                        trackers = trackersStatData,
                    )
                }
                // SY -->
            }
            .flowOn(Dispatchers.IO)
            .launchIn(viewModelScope)
        // SY <--
    }

    // P26-606: session cache so toggling doesn't reload the whole aggregate each time.
    @Volatile private var libraryCache: List<LibraryManga>? = null
    @Volatile private var tracksCache: Map<Long, List<Track>>? = null

    private suspend fun cachedLibraryManga(): List<LibraryManga> =
        libraryCache ?: getLibraryManga.await().also { libraryCache = it }

    private suspend fun cachedTracksPerManga(): Map<Long, List<Track>> =
        tracksCache ?: getTracksPerManga.await().also { tracksCache = it }

    private fun getGlobalUpdateItemCount(libraryManga: List<LibraryManga>): Int {
        val includedCategories = preferences.updateCategories.get().map { it.toLong() } /* SY --> */.toSet()/* SY <-- */
        val excludedCategories = preferences.updateCategoriesExclude.get().map { it.toLong() }.toSet() - includedCategories // KLIB-NEW-07
        val updateRestrictions = preferences.autoUpdateMangaRestrictions.get()

        return libraryManga.filter {
            val included = includedCategories.isEmpty() || it.categories.intersect(includedCategories).isNotEmpty()
            val excluded = it.categories.intersect(excludedCategories).isNotEmpty()
            included && !excluded
        }
            .fastCountNot {
                it.manga.updateStrategy == eu.kanade.tachiyomi.source.model.UpdateStrategy.ONLY_FETCH_ONCE ||
                    (MANGA_NON_COMPLETED in updateRestrictions && it.manga.status == MangaStatus.Completed) ||
                    (MANGA_HAS_UNREAD in updateRestrictions && it.unreadCount != 0L) ||
                    (MANGA_NON_READ in updateRestrictions && it.totalChapters > 0 && !it.hasStarted)
            }
    }

    private suspend fun getMangaTrackMap(
        libraryManga: List<LibraryManga>,
        constituentsByMergeId: Map<Long, List<tachiyomi.domain.manga.model.Manga>> = emptyMap(),
    ): Map<Long, List<Track>> {
        val loggedInTrackerIds = loggedInTrackers.map { it.id }.toHashSet()
        if (loggedInTrackerIds.isEmpty()) return emptyMap()

        val tracksPerManga = cachedTracksPerManga()
        return libraryManga.associate { manga ->
            // Tracks made before a merge sit on the constituents; count
            // them for the merged title, its own track winning per tracker.
            val constituentTracks = constituentsByMergeId[manga.id].orEmpty()
                .flatMap { tracksPerManga[it.id].orEmpty() }
            val tracks = (tracksPerManga[manga.id].orEmpty() + constituentTracks)
                .fastFilter { it.trackerId in loggedInTrackerIds }
                .distinctBy { it.trackerId }

            manga.id to tracks
        }
    }

    private fun getScoredMangaTrackMap(mangaTrackMap: Map<Long, List<Track>>): Map<Long, List<Track>> {
        return mangaTrackMap.mapNotNull { (mangaId, tracks) ->
            val trackList = tracks.mapNotNull { track ->
                track.takeIf { it.score > 0.0 }
            }
            if (trackList.isEmpty()) return@mapNotNull null
            mangaId to trackList
        }.toMap()
    }

    private fun getTrackMeanScore(scoredMangaTrackMap: Map<Long, List<Track>>): Double {
        return scoredMangaTrackMap
            .map { (_, tracks) ->
                tracks.map(::get10PointScore).average()
            }
            .fastFilter { !it.isNaN() }
            .average()
    }

    private fun get10PointScore(track: Track): Double {
        val service = trackerManager.get(track.trackerId)!!
        return service.get10PointScore(track)
    }

    // SY -->
    fun toggleReadManga() {
        _allRead.value = !_allRead.value
    }
    // SY <--
}
