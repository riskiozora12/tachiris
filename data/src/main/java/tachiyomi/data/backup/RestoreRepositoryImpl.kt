package tachiyomi.data.backup

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import tachiyomi.data.Database
import tachiyomi.domain.backup.model.RestoredHistory
import tachiyomi.domain.backup.model.RestoredManga
import tachiyomi.domain.backup.model.RestoredMergeSettings
import tachiyomi.domain.backup.model.RestoredMergedEntry
import tachiyomi.domain.backup.repository.RestoreRepository
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ContentAccess
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MergedEntry
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.repository.TrackRepository
import kotlin.math.max
import kotlin.time.Instant

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class RestoreRepositoryImpl(
    private val database: Database,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val trackRepository: TrackRepository,
    // SY -->
    private val mangaMergeRepository: MangaMergeRepository,
    // SY <--
) : RestoreRepository {

    override suspend fun restoreManga(
        entries: List<RestoredManga>,
        // SY -->
        isSync: Boolean,
        // SY <--
        update: suspend (Manga) -> MangaUpdate,
    ): /* SY --> */List<String>/* SY <-- */ {
        // SY -->
        val syncingFlag = if (isSync) SYNCING else NOT_SYNCING
        val warnings = mutableListOf<String>()
        // SY <--
        database.transaction {
            entries.forEach { entry ->
                // A cancelled restore stops between entries and rolls the whole batch back
                currentCoroutineContext().ensureActive()
                // SY --> P11-102: restore() reports whether this copy is newer than the local
                // one, which is what lets an absent row mean "deleted on the other device".
                val (manga, replacesParts) = restore(entry, /* SY --> */ syncingFlag /* SY <-- */)
                mangaRepository.update(update(manga))
                warnings += restoreMergedManga(
                    manga,
                    entry.mergedEntries,
                    entry.mergeSettings,
                    replace = replacesParts && entry.replacesMergedEntries,
                )
                // SY <--
            }
        }
        // SY -->
        return warnings
        // SY <--
    }

    private suspend fun restore(entry: RestoredManga, /* SY --> */ syncingFlag: Long /* SY <-- */): Pair<Manga, Boolean> {
        val dbManga = mangaRepository.getMangaByUrlAndSourceId(entry.manga.url, entry.manga.source)
        // SY -->
        val isSync = syncingFlag == SYNCING
        val keepsLocalManga = isSync && dbManga != null && dbManga.version > entry.manga.version
        // SY <--
        val manga = when {
            dbManga == null -> entry.manga.copy(id = insertManga(entry.manga, /* SY --> */ syncingFlag /* SY <-- */))
            // SY -->
            keepsLocalManga -> dbManga
            // SY <--
            else -> updateManga(mergeManga(entry.manga, dbManga, /* SY --> */ isSync /* SY <-- */), /* SY --> */ syncingFlag /* SY <-- */)
        }

        // SY -->
        // At the same version the server may hold a copy uploaded before this device synced its categories. So an equal
        // version with a later time keeps the local categories, and two devices can differ until one edits the manga.
        // A device that loses the version race to one that does not sync categories can lose a fresh assignment.
        val clearsCategories = entry.replacesCategories && (dbManga == null || dbManga.version < entry.manga.version)
        // SY <--
        // Manual restore replaces categories consistently, including clearing them when the
        // backup has none; sync keeps the version-gated behaviour above (P23-CAT-03).
        if (!isSync || ((entry.categoryIds.isNotEmpty() || clearsCategories) && !keepsLocalManga)) {
            mangaRepository.setMangaCategories(manga.id, entry.categoryIds)
        }
        restoreChapters(manga, entry.chapters, /* SY --> */ syncingFlag /* SY <-- */)
        // SY --> P11-102: only a sync copy that is strictly newer than the local row may
        // delete local tracking / excluded scanlators / merged entries by leaving them out.
        // At the same version the server may hold a copy from before this device added them,
        // and a file restore never deletes by absence.
        val replacesParts = isSync && dbManga != null && entry.manga.version > dbManga.version
        restoreTracking(manga, entry.tracks, replace = replacesParts && entry.replacesTracks)
        restoreHistory(manga, entry.history)
        restoreExcludedScanlators(manga, entry.excludedScanlators, replace = replacesParts && entry.replacesExcludedScanlators)
        return manga to replacesParts
        // SY <--
    }

    private fun mergeManga(manga: Manga, dbManga: Manga, /* SY --> */ isSync: Boolean /* SY <-- */): Manga {
        val details = if (dbManga.initialized || !manga.initialized) dbManga else manga
        return dbManga.copy(
            favoriteAt = if (/* SY --> */ (!isSync && dbManga.favorite) /* SY <-- */ || manga.favorite) {
                listOfNotNull(dbManga.favoriteAt, manga.favoriteAt)
                    .filter { it > Manga.UNKNOWN_FAVORITE_AT }
                    .minOrNull()
                    ?: Manga.UNKNOWN_FAVORITE_AT
            } else {
                null
            },
            // SY -->
            ogTitle = details.ogTitle,
            ogArtist = details.ogArtist,
            ogAuthor = details.ogAuthor,
            ogDescription = details.ogDescription,
            ogGenre = details.ogGenre,
            ogStatus = details.ogStatus,
            ogThumbnailUrl = details.ogThumbnailUrl,
            // SY <--
            altTitles = details.altTitles,
            banner = details.banner,
            language = details.language,
            contentRating = details.contentRating,
            rating = details.rating,
            preferredReadingMode = details.preferredReadingMode,
            originalLanguage = details.originalLanguage,
            externalLinks = details.externalLinks,
            extraInfo = details.extraInfo,
            trackers = details.trackers,
            stats = details.stats,
            updateStrategy = details.updateStrategy,
            initialized = dbManga.initialized || manga.initialized,
            // Merge both backup and local data with local winning
            memo = JsonObject(manga.memo + dbManga.memo),
            nextUpdate = dbManga.nextUpdate ?: manga.nextUpdate,
            // SY -->
            // Notes and flags are always in the backup; the incoming copy
            // wins. They used to keep the local values, so a notes edit
            // from the other device never landed even when restored.
            notes = manga.notes,
            viewerFlags = manga.viewerFlags,
            chapterFlags = manga.chapterFlags,
            // Custom info is absent when the sender does not sync it: an
            // absent field from a not-newer copy must not wipe local custom
            // info, while a newer copy clearing it is a real edit.
            userTitle = if (isSync && manga.version <= dbManga.version) {
                manga.userTitle ?: dbManga.userTitle
            } else {
                manga.userTitle
            },
            userAuthor = if (isSync && manga.version <= dbManga.version) {
                manga.userAuthor ?: dbManga.userAuthor
            } else {
                manga.userAuthor
            },
            userArtist = if (isSync && manga.version <= dbManga.version) {
                manga.userArtist ?: dbManga.userArtist
            } else {
                manga.userArtist
            },
            userThumbnailUrl = if (isSync && manga.version <= dbManga.version) {
                manga.userThumbnailUrl ?: dbManga.userThumbnailUrl
            } else {
                manga.userThumbnailUrl
            },
            userDescription = if (isSync && manga.version <= dbManga.version) {
                manga.userDescription ?: dbManga.userDescription
            } else {
                manga.userDescription
            },
            userGenre = if (isSync && manga.version <= dbManga.version) {
                manga.userGenre ?: dbManga.userGenre
            } else {
                manga.userGenre
            },
            userStatus = if (isSync && manga.version <= dbManga.version) {
                manga.userStatus ?: dbManga.userStatus
            } else {
                manga.userStatus
            },
            version = if (isSync) manga.version else dbManga.version,
            lastModifiedAt = if (isSync) manga.lastModifiedAt else dbManga.lastModifiedAt,
            // SY <--
        )
    }

    private suspend fun updateManga(manga: Manga, /* SY --> */ syncingFlag: Long /* SY <-- */): Manga {
        database.mangaQueries.updateFromBackup(
            userFavoriteAt = manga.favoriteAt,
            // SY -->
            remoteArtist = manga.ogArtist,
            remoteAuthor = manga.ogAuthor,
            remoteDescription = manga.ogDescription,
            remoteGenre = manga.ogGenre,
            remoteTitle = manga.ogTitle,
            remoteStatus = MangaStatus.fromCode(manga.ogStatus.toInt()),
            remoteCover = manga.ogThumbnailUrl,
            // SY <--
            stateChapterLastUpdate = manga.lastUpdate,
            stateInitialized = manga.initialized,
            userReaderFlags = manga.viewerFlags,
            userChapterFlags = manga.chapterFlags,
            stateCoverLastModified = manga.coverLastModified,
            id = manga.id,
            remoteUpdateStrategy = manga.updateStrategy,
            userNotes = manga.notes,
            remoteMemo = manga.memo,
            // SY -->
            stateVersion = manga.version,
            stateLastModifiedAt = manga.lastModifiedAt,
            stateIsSyncing = syncingFlag,
            userTitle = manga.userTitle,
            userAuthor = manga.userAuthor,
            userArtist = manga.userArtist,
            userThumbnailUrl = manga.userThumbnailUrl,
            userDescription = manga.userDescription,
            userGenre = manga.userGenre,
            userStatus = manga.userStatus,
            // SY <--
            remoteAltTitles = manga.altTitles,
            remoteBanner = manga.banner,
            remoteLanguage = manga.language,
            remoteContentRating = manga.contentRating,
            remoteRating = manga.rating,
            remoteReadingMode = manga.preferredReadingMode?.code?.toLong(),
            remoteOriginalLanguage = manga.originalLanguage,
            remoteExternalLinks = manga.externalLinks,
            remoteExtraInfo = manga.extraInfo,
            remoteTrackers = manga.trackers,
            remoteStats = manga.stats,
        )
        return manga
    }

    private suspend fun insertManga(manga: Manga, /* SY --> */ syncingFlag: Long /* SY <-- */): Long {
        return database.mangaQueries.insertReturningId(
            userFavoriteAt = manga.favoriteAt,
            sourceId = manga.source,
            remoteUrl = manga.url,
            // SY -->
            remoteArtist = manga.ogArtist,
            remoteAuthor = manga.ogAuthor,
            remoteDescription = manga.ogDescription,
            remoteGenre = manga.ogGenre,
            remoteTitle = manga.ogTitle,
            remoteStatus = MangaStatus.fromCode(manga.ogStatus.toInt()),
            remoteCover = manga.ogThumbnailUrl,
            // SY <--
            stateChapterLastUpdate = manga.lastUpdate,
            stateChapterNextUpdate = null,
            stateChapterFetchInterval = 0L,
            stateInitialized = manga.initialized,
            userReaderFlags = manga.viewerFlags,
            userChapterFlags = manga.chapterFlags,
            stateCoverLastModified = manga.coverLastModified,
            remoteUpdateStrategy = manga.updateStrategy,
            userNotes = manga.notes,
            remoteMemo = manga.memo,
            // SY -->
            stateVersion = manga.version,
            stateLastModifiedAt = manga.lastModifiedAt,
            stateIsSyncing = syncingFlag,
            userTitle = manga.userTitle,
            userAuthor = manga.userAuthor,
            userArtist = manga.userArtist,
            userThumbnailUrl = manga.userThumbnailUrl,
            userDescription = manga.userDescription,
            userGenre = manga.userGenre,
            userStatus = manga.userStatus,
            // SY <--
            remoteAltTitles = manga.altTitles,
            remoteBanner = manga.banner,
            remoteLanguage = manga.language,
            remoteContentRating = manga.contentRating,
            remoteRating = manga.rating,
            remoteReadingMode = manga.preferredReadingMode?.code?.toLong(),
            remoteOriginalLanguage = manga.originalLanguage,
            remoteExternalLinks = manga.externalLinks,
            remoteExtraInfo = manga.extraInfo,
            remoteTrackers = manga.trackers,
            remoteStats = manga.stats,
        )
            .awaitAsOne()
    }

    private suspend fun restoreChapters(manga: Manga, restoredChapters: List<Chapter>, /* SY --> */ syncingFlag: Long /* SY <-- */) {
        // SY -->
        val isSync = syncingFlag == SYNCING
        // SY <--
        val dbChaptersByUrl = chapterRepository.getChapterByMangaId(manga.id)
            .associateBy { it.url }

        val (existingChapters, newChapters) = restoredChapters
            .groupBy { it.url }
            .map { (_, copies) ->
                copies.reduce { kept, other ->
                    kept.copy(
                        read = kept.read || other.read,
                        bookmark = kept.bookmark || other.bookmark,
                        lastPageRead = max(kept.lastPageRead, other.lastPageRead),
                    )
                }
            }
            .mapNotNull {
                val chapter = it.copy(mangaId = manga.id)

                val dbChapter = dbChaptersByUrl[chapter.url]
                    ?: // New chapter
                    return@mapNotNull chapter

                if (chapter.forComparison() == dbChapter.forComparison()) {
                    // Same state; skip
                    return@mapNotNull null
                }
                // SY -->
                if (isSync && dbChapter.version > chapter.version) return@mapNotNull null
                // SY <--

                chapter
                    .copyFrom(dbChapter)
                    .copy(
                        id = dbChapter.id,
                        // SY -->
                        read = chapter.read || (!isSync && dbChapter.read),
                        bookmark = chapter.bookmark || (!isSync && dbChapter.bookmark),
                        lastPageRead = if (isSync) chapter.lastPageRead else max(chapter.lastPageRead, dbChapter.lastPageRead),
                        // SY <--
                        dateFetch = dbChapter.dateFetch,
                        sourceOrder = dbChapter.sourceOrder,
                        version = if (isSync) chapter.version else max(chapter.version, dbChapter.version),
                        lastModifiedAt = if (isSync) {
                            chapter.lastModifiedAt
                        } else {
                            max(chapter.lastModifiedAt, dbChapter.lastModifiedAt)
                        },
                        // Merge both backup and local data with local winning
                        memo = JsonObject(chapter.memo + dbChapter.memo),
                    )
            }
            .partition { it.id > 0 }

        newChapters.forEach { chapter ->
            database.chapterQueries.insertReturningId(
                mangaId = chapter.mangaId,
                remoteUrl = chapter.url,
                remoteName = chapter.name,
                remoteScanlators = chapter.scanlators,
                remoteVolume = chapter.volume,
                remoteNumber = chapter.number,
                remoteLanguage = chapter.language,
                remoteContentAccess = chapter.contentAccess.code.toLong(),
                remoteUnlockAt = (chapter.contentAccess as? ContentAccess.Scheduled)?.unlockAt,
                remoteNote = chapter.note,
                remoteThumbnail = chapter.thumbnail,
                remoteStats = chapter.stats,
                remoteHasMusic = chapter.hasMusic,
                userRead = chapter.read,
                userBookmark = chapter.bookmark,
                userLastPageRead = chapter.lastPageRead,
                remoteOrder = chapter.sourceOrder,
                stateDateFetch = chapter.dateFetch,
                remoteDateUpload = chapter.dateUpload,
                remoteMemo = chapter.memo,
                // SY -->
                stateLastModifiedAt = chapter.lastModifiedAt,
                stateVersion = chapter.version,
                stateIsSyncing = syncingFlag,
                // SY <--
            )
                .awaitAsOneOrNull()
        }
        existingChapters.forEach { chapter ->
            database.chapterQueries.updateFromBackup(
                userRead = chapter.read,
                userBookmark = chapter.bookmark,
                userLastPageRead = chapter.lastPageRead,
                id = chapter.id,
                remoteMemo = chapter.memo,
                // SY -->
                stateLastModifiedAt = chapter.lastModifiedAt,
                stateVersion = chapter.version,
                stateIsSyncing = syncingFlag,
                // SY <--
            )
        }
    }

    private fun Chapter.forComparison() =
        this.copy(id = 0L, mangaId = 0L, dateFetch = Instant.DISTANT_PAST, dateUpload = null)

    private suspend fun restoreHistory(manga: Manga, restoredHistory: List<RestoredHistory>) {
        if (restoredHistory.isEmpty()) return
        val chapterIdsByUrl = chapterRepository.getChapterByMangaId(manga.id).associate { it.url to it.id }
        val dbHistoryByChapterId = database.historyQueries
            .getHistoryByMangaId(manga.id)
            .awaitAsList()
            .associateBy { it.chapter_id }

        val toUpdate = restoredHistory
            // Chapter doesn't exist; skip
            .filter { it.chapterUrl in chapterIdsByUrl }
            // A backup of a library that still had duplicate chapters carries a history entry for
            // each copy; they are one chapter now, read as late as any copy and for as long as all
            .groupBy { chapterIdsByUrl.getValue(it.chapterUrl) }
            .map { (chapterId, copies) ->
                val readAt = copies.mapNotNull { it.readAt }.maxOrNull()
                val readDuration = copies.sumOf { it.readDuration }
                val dbHistory = dbHistoryByChapterId[chapterId]
                    // New history entry
                    ?: return@map Triple(chapterId, readAt, readDuration)

                // Update history entry
                Triple(
                    chapterId,
                    listOfNotNull(readAt, dbHistory.read_at).maxOrNull(),
                    max(readDuration, dbHistory.read_duration) - dbHistory.read_duration,
                )
            }

        // SY -->
        val chapterIdsWithPendingDeletion = database.historyQueries
            .getPendingHistoryDeletionChapterIdsByMangaId(manga.id)
            .awaitAsList()
            .toSet()
        // SY <--
        toUpdate.forEach { (chapterId, readAt, readDuration) ->
            // SY -->
            if (chapterId in chapterIdsWithPendingDeletion) return@forEach
            // SY <--
            database.historyQueries.upsert(chapterId = chapterId, readAt = readAt, readDuration = readDuration)
        }
    }

    private suspend fun restoreTracking(manga: Manga, restoredTracks: List<Track>, /* SY --> */ replace: Boolean = false /* SY <-- */) {
        val dbTrackByTrackerId = trackRepository.getTracksByMangaId(manga.id).associateBy { it.trackerId }

        // SY --> P11-102: a tracker the newer copy no longer lists was unbound there.
        if (replace) {
            val keptTrackerIds = restoredTracks.mapTo(mutableSetOf()) { it.trackerId }
            dbTrackByTrackerId.values
                .filter { it.trackerId !in keptTrackerIds }
                .forEach { trackRepository.delete(manga.id, it.trackerId) }
        }
        // SY <--

        val (existingTracks, newTracks) = restoredTracks
            .mapNotNull { track ->
                val dbTrack = dbTrackByTrackerId[track.trackerId]
                    ?: // New track
                    return@mapNotNull track.copy(
                        id = 0, // Let DB assign new ID
                        mangaId = manga.id,
                    )

                // Merge: progress never goes backwards, other fields come
                // from the backup when it carries them.
                dbTrack.copy(
                    remoteId = track.remoteId.takeIf { it != 0L } ?: dbTrack.remoteId,
                    libraryId = track.libraryId ?: dbTrack.libraryId,
                    title = track.title.ifBlank { dbTrack.title },
                    lastChapterRead = max(track.lastChapterRead, dbTrack.lastChapterRead),
                    totalChapters = max(track.totalChapters, dbTrack.totalChapters),
                    status = track.status,
                    score = if (track.score > 0) track.score else dbTrack.score,
                    remoteUrl = track.remoteUrl.ifBlank { dbTrack.remoteUrl },
                    startDate = track.startDate ?: dbTrack.startDate,
                    finishDate = track.finishDate ?: dbTrack.finishDate,
                    private = track.private,
                )
            }
            .partition { it.id > 0 }

        if (newTracks.isNotEmpty()) {
            trackRepository.upsertAll(newTracks)
        }

        existingTracks.forEach { track ->
            database.manga_trackQueries.update(
                mangaId = track.mangaId,
                trackerId = track.trackerId,
                remoteId = track.remoteId,
                libraryId = track.libraryId,
                title = track.title,
                lastChapterRead = track.lastChapterRead,
                totalChapters = track.totalChapters,
                status = track.status,
                score = track.score,
                remoteUrl = track.remoteUrl,
                startDate = track.startDate,
                finishDate = track.finishDate,
                `private` = track.private,
                id = track.id,
            )
        }
    }

    private suspend fun restoreExcludedScanlators(
        manga: Manga,
        excludedScanlators: List<String>,
        /* SY --> */
        replace: Boolean = false, /* SY <-- */
    ) {
        // SY --> P11-102: a scanlator the newer copy no longer excludes was un-excluded there.
        if (replace) {
            val kept = excludedScanlators.toSet()
            val removed = database.excluded_scanlatorQueries
                .getExcludedScanlatorsByMangaId(manga.id)
                .awaitAsList()
                .filter { it !in kept }
            if (removed.isNotEmpty()) {
                database.excluded_scanlatorQueries.remove(mangaId = manga.id, scanlators = removed)
            }
        }
        // SY <--
        excludedScanlators.forEach { database.excluded_scanlatorQueries.insert(manga.id, it) }
    }

    // SY -->
    private suspend fun restoreMergedManga(
        mergeManga: Manga,
        backupMergedEntries: List<RestoredMergedEntry>,
        mergeSettings: RestoredMergeSettings?,
        replace: Boolean = false,
    ): List<String> {
        // An empty list on a newer copy means the merge was undone there.
        if (backupMergedEntries.isEmpty()) {
            if (replace) mangaMergeRepository.deleteByMergeId(mergeManga.id)
            return emptyList()
        }
        val mergeMangaId = mergeManga.id
        // A reference the backup does not contain (an old or foreign backup)
        // is dropped, but never silently: the caller puts it in the error log.
        val warnings = mutableListOf<String>()
        val entries = backupMergedEntries.mapNotNull { ref ->
            val entryManga = mangaRepository.getMangaByUrlAndSourceId(ref.mangaUrl, ref.mangaSourceId)
            if (entryManga == null) {
                warnings += "Merged entry '${mergeManga.ogTitle}' lost a source: " +
                    "${ref.mangaUrl} (source ${ref.mangaSourceId}) is not in the backup"
                return@mapNotNull null
            }
            MergedEntry(
                id = -1,
                mergeId = mergeMangaId,
                mangaId = entryManga.id,
                fetchChapterUpdates = ref.fetchChapterUpdates,
                downloadChapters = ref.downloadChapters,
                chapterPriority = ref.chapterPriority,
            )
        }
        mergeSettings?.let { settings ->
            val infoMangaId = if (settings.infoMangaSourceId != 0L) {
                mangaRepository.getMangaByUrlAndSourceId(settings.infoMangaUrl, settings.infoMangaSourceId)?.id
            } else {
                null
            }
            mangaMergeRepository.insertMerge(mergeMangaId, settings.chapterSortMode, infoMangaId, settings.copyReadState)
        }
        val dbMergedEntries = mangaMergeRepository.getEntriesById(mergeMangaId)
        // SY --> P11-102: entries the newer copy no longer lists were unmerged there, and
        // settings of entries it still lists follow the newer copy instead of staying stale.
        if (replace) {
            val keptMangaIds = entries.mapTo(mutableSetOf()) { it.mangaId }
            dbMergedEntries
                .filter { it.mangaId !in keptMangaIds }
                .forEach { mangaMergeRepository.deleteById(it.id) }
        }
        // P19-407: dedup within the backup itself.
        entries.distinctBy { it.mangaId }.filter { it.mangaId != mergeMangaId }.forEach { entry ->
            val existing = dbMergedEntries.firstOrNull { it.mangaId == entry.mangaId }
            if (existing == null) {
                mangaMergeRepository.insert(entry)
            } else if (replace) {
                mangaMergeRepository.updateAllEntries(listOf(entry.copy(id = existing.id)))
            }
        }
        return warnings
    }

    // SY <--
}

// SY -->
private const val SYNCING = 1L
private const val NOT_SYNCING = 0L
// SY <--
