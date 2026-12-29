package mihon.domain.migration.usecases

import dev.zacsweers.metro.Inject
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.manga.model.hasCustomInfo
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import mihon.core.metro.AppCoroutineScope
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.RemoveHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.toHistoryUpdate
import tachiyomi.domain.manga.interactor.SetMangaUserInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.DeleteTrack
import tachiyomi.domain.track.interactor.UpsertTrack
import kotlin.time.Clock

@Inject
class MigrateMangaUseCase(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val sourcePreferences: SourcePreferences,
    private val trackerManager: TrackerManager,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val updateManga: UpdateManga,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    // SY -->
    private val getHistoryByMangaId: GetHistory,
    // SY <--
    private val updateChapter: UpdateChapter,
    // SY -->
    private val updateHistory: UpsertHistory,
    // P11-402
    private val removeHistory: RemoveHistory,
    // SY <--
    private val getCategories: GetCategories,
    private val setMangaCategories: SetMangaCategories,
    private val getTracks: GetTracks,
    private val upsertTrack: UpsertTrack,
    private val deleteTrack: DeleteTrack,
    private val coverCache: CoverCache,
    // SY -->
    private val setMangaUserInfo: SetMangaUserInfo,
    // SY <--
    private val updateMangaFromRemote: UpdateMangaFromRemote,
) {
    private val enhancedServices by lazy { trackerManager.trackers.filterIsInstance<EnhancedTracker>() }

    /**
     * SY -->
     * Returns true only when the target entry was fully saved. On failure
     * the current entry is left untouched (still in the library / history),
     * so a failed migration never loses the original.
     * SY <--
     */
    suspend operator fun invoke(
        current: Manga,
        target: Manga,
        replace: Boolean,
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ): Boolean {
        if (current.id == target.id) return false
        val targetSource = sourceManager.get(target.source) ?: return false
        val currentSource = sourceManager.get(current.source)
        val flags = sourcePreferences.migrationFlags.get()

        // SY --> P11-402: source chapters whose history was copied to the target; in replace
        // mode their source rows are deleted after the target is saved, so the reading
        // duration moves instead of being counted twice.
        val copiedHistorySourceChapterIds = mutableListOf<Long>()
        // SY <--
        try {
            val _ = updateMangaFromRemote(
                target,
                updateChapters = true,
                // SY -->
                throttleFunc = throttleFunc,
                // SY <--
            ).getOrThrow()

            // Update chapters read state, history, bookmark and dateFetch
            if (MigrationFlag.CHAPTER in flags) {
                // SY -->
                val targetChapters = getChaptersByMangaId.await(target.id)
                val currentChapters = getChaptersByMangaId.await(current.id)
                // SY <--
                // SY -->
                val historyUpdates = mutableListOf<HistoryUpdate>()
                val targetHistory = getHistoryByMangaId.await(target.id)
                val currentHistory = getHistoryByMangaId.await(current.id)
                // SY <--

                val maxChapterRead = /* SY --> */currentChapters/* SY <-- */
                    .filter { it.read }
                    .maxOfOrNull { it.chapterNumber }

                // PERF-17-04: index by chapter number / id instead of O(n*m) finds
                val currentByNumber = currentChapters
                    .filter { it.isRecognizedNumber }
                    .associateBy { it.chapterNumber }
                val currentHistoryByChapterId = currentHistory.associateBy { it.chapterId }
                val targetHistoryChapterIds = targetHistory.mapTo(mutableSetOf()) { it.chapterId }
                val chapterUpdates = /* SY --> */targetChapters/* SY <-- */
                    .filter { it.isRecognizedNumber }
                    .mapNotNull { mangaChapter ->
                        val prevChapter = currentByNumber[mangaChapter.chapterNumber]
                        val markRead = maxChapterRead != null &&
                            mangaChapter.chapterNumber <= maxChapterRead && !mangaChapter.read
                        if (prevChapter == null && !markRead) return@mapNotNull null

                        // SY -->
                        if (prevChapter != null) {
                            val updatedHistory = currentHistoryByChapterId[prevChapter.id]
                            val chapterHasHistory =
                                mangaChapter.read && mangaChapter.id in targetHistoryChapterIds

                            if (updatedHistory != null && !chapterHasHistory) {
                                // SY --> P11-402: replace moves the duration (the source row is
                                // deleted below); copy keeps the source in the library, so the
                                // target gets the read time with zero duration instead of a
                                // second copy of the same reading time.
                                val moved = updatedHistory.copy(
                                    chapterId = mangaChapter.id,
                                    readDuration = if (replace) updatedHistory.readDuration else 0L,
                                )
                                moved.toHistoryUpdate()?.let {
                                    historyUpdates.add(it)
                                    if (replace) copiedHistorySourceChapterIds.add(prevChapter.id)
                                }
                                // SY <--
                            }
                        }
                        // SY <--

                        ChapterUpdate(mangaChapter.id) {
                            if (prevChapter != null) {
                                dateFetch = prevChapter.dateFetch
                                bookmark = prevChapter.bookmark
                                // SY -->
                                lastPageRead = prevChapter.lastPageRead
                                // SY <--
                            }

                            if (maxChapterRead != null && mangaChapter.chapterNumber <= maxChapterRead) {
                                read = true
                            }
                        }
                    }

                updateChapter.awaitAll(chapterUpdates)
                // SY -->
                updateHistory.awaitAll(historyUpdates)
                // SY <--
            }

            // Update categories
            if (MigrationFlag.CATEGORY in flags) {
                val categoryIds = getCategories.await(current.id).map { it.id }
                setMangaCategories.await(target.id, categoryIds)
            }

            // Update track
            // P22-TRK-04: never overwrite a target binding wholesale.
            // Same tracker + same remote entry: merge progress/score max.
            // Same tracker, different remote entry: keep target's binding.
            // Copy mode does not duplicate a binding onto two manga;
            // replace mode moves it and deletes the current rows below.
            val targetTracksByTracker = getTracks.await(target.id).associateBy { it.trackerId }
            val currentTracks = getTracks.await(current.id)
            currentTracks.mapNotNull { track ->
                val existing = targetTracksByTracker[track.trackerId]
                when {
                    existing != null && existing.remoteId == track.remoteId -> existing.copy(
                        lastChapterRead = maxOf(existing.lastChapterRead, track.lastChapterRead),
                        score = maxOf(existing.score, track.score),
                    )
                    existing != null -> null
                    !replace -> null
                    else -> {
                        val updatedTrack = track.copy(mangaId = target.id)
                        val service = enhancedServices
                            .firstOrNull { it.isTrackFrom(updatedTrack, current, currentSource) }
                        if (service != null) {
                            service.migrateTrack(updatedTrack, target, targetSource)
                        } else {
                            updatedTrack
                        }
                    }
                }
            }
                .takeIf { it.isNotEmpty() }
                ?.let { upsertTrack.awaitAll(it) }
            if (replace) {
                currentTracks.forEach { deleteTrack.await(current.id, it.trackerId) }
            }

            // SY -->
            // Update custom cover and custom manga info (recheck if they exist)
            if (MigrationFlag.CUSTOM_MANGA_INFO in flags) {
                if (current.hasCustomCover(coverCache)) {
                    coverCache.getCustomCoverFile(current.id).inputStream().use {
                        coverCache.setCustomCoverToCache(target, it)
                    }
                }
                if (current.hasCustomInfo()) {
                    setMangaUserInfo.set(
                        mangaId = target.id,
                        title = current.userTitle,
                        author = current.userAuthor,
                        artist = current.userArtist,
                        thumbnailUrl = current.userThumbnailUrl,
                        description = current.userDescription,
                        genre = current.userGenre,
                        status = current.userStatus,
                    )
                }
            }
            // SY <--

            val currentMangaUpdate = MangaUpdate(current.id) {
                favoriteAt = null
            }
                .takeIf { replace }
            val targetMangaUpdate = MangaUpdate(target.id) {
                // SY -->
                // Replace preserves the original's library state: a library
                // entry stays in the library (same favorite date), a
                // history-only entry stays history-only instead of being
                // silently added to the library. Copy adds the target to
                // the library without overwriting an existing favorite date.
                favoriteAt = if (replace) {
                    target.favoriteAt ?: current.favoriteAt
                } else {
                    target.favoriteAt ?: Clock.System.now()
                }
                // SY <--
                chapterFlags = current.chapterFlags
                viewerFlags = current.viewerFlags
                if (MigrationFlag.NOTES in flags) notes = current.notes
            }

            // The original is only unfavorited in the same update that saves
            // the target, after chapters/history/categories/tracks moved.
            updateManga.awaitAll(listOfNotNull(currentMangaUpdate, targetMangaUpdate))

            // SY --> P11-402: only now that the target is saved, drop the source history
            // rows that were copied over (with sync tombstones, so they do not return).
            if (replace && copiedHistorySourceChapterIds.isNotEmpty()) {
                removeHistory.awaitChapterIds(copiedHistorySourceChapterIds)
            }
            // SY <--

            // Delete downloaded only after the target is saved, so a failed
            // migration cannot delete the original's downloads.
            if (MigrationFlag.REMOVE_DOWNLOAD in flags && currentSource != null) {
                // Not awaited, so a slow storage delete doesn't hold up the migration
                scope.launch { downloadManager.deleteManga(current, currentSource) }
            }
            return true
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
            return false
        }
    }
}
