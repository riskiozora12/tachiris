package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import app.cash.sqldelight.db.SqlDriver
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import exh.metadata.metadata.syMetadata
import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import logcat.LogPriority
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.getLibraryQuery
import tachiyomi.data.subscribeToList
import tachiyomi.data.subscribeToOne
import tachiyomi.data.subscribeToOneOrNull
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.model.MangaTombstoneKey
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaUserInfoUpdate
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.model.RemovedManga
import tachiyomi.domain.manga.model.StaleMangaCandidate
import tachiyomi.domain.manga.repository.MangaRepository
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class MangaRepositoryImpl(
    private val database: Database,
    // SY -->
    private val driver: SqlDriver,
    // SY <--
) : MangaRepository {

    override suspend fun getMangaById(id: Long): Manga {
        return database.mangaQueries
            .getMangaById(id, MangaMapper::mapManga)
            .awaitAsOne()
    }

    override fun getMangaByIdAsFlow(id: Long): Flow<Manga> {
        return database.mangaQueries
            .getMangaById(id, MangaMapper::mapManga)
            .subscribeToOne()
    }

    override suspend fun getMangaByUrlAndSourceId(url: String, sourceId: Long): Manga? {
        return database.mangaQueries
            .getMangaByUrlAndSource(sourceId = sourceId, remoteUrl = url, mapper = MangaMapper::mapManga)
            .awaitAsOneOrNull()
    }

    override fun getMangaByUrlAndSourceIdAsFlow(url: String, sourceId: Long): Flow<Manga?> {
        return database.mangaQueries
            .getMangaByUrlAndSource(sourceId = sourceId, remoteUrl = url, mapper = MangaMapper::mapManga)
            .subscribeToOneOrNull()
    }

    override suspend fun getFavorites(): List<Manga> {
        return database.mangaQueries
            .getFavorites(MangaMapper::mapManga)
            .awaitAsList()
    }

    // SY -->
    override suspend fun getFavoriteMangaIds(): Set<Long> {
        return database.mangaQueries
            .getFavoriteMangaIds()
            .awaitAsList()
            .toSet()
    }
    // SY <--

    override suspend fun getReadMangaNotInLibrary(): List<Manga> {
        return database.mangaQueries
            .getReadMangaNotInLibrary(MangaMapper::mapManga)
            .awaitAsList()
    }

    override suspend fun getLibraryManga(): List<LibraryManga> {
        /* SY --> */return getLibraryQuery(driver)/* SY <-- */
            .awaitAsList()
            .map(MangaMapper::mapLibraryView)
        // SY -->
//        return database.libraryViewQueries
//            .library(MangaMapper::mapLibraryManga)
//            .awaitAsList()
        // SY <--
    }

    override fun getLibraryMangaAsFlow(): Flow<List<LibraryManga>> {
        // SY -->
        // The raw LibraryQuery is now a listenable Query (it declares its own table keys),
        // so a single subscription serves the whole flow. The previous implementation ran
        // the full library query twice per emission: once through the generated libraryView
        // query (its result was thrown away, it only existed to receive table notifications)
        // and once through the raw query that produced the actual values.
        return getLibraryQuery(driver)
            .subscribeToList()
            .map { rows -> rows.map(MangaMapper::mapLibraryView) }
        // SY <--
    }

    override fun getFavoritesBySourceId(sourceId: Long): Flow<List<Manga>> {
        return database.mangaQueries
            .getFavoriteBySourceId(sourceId, MangaMapper::mapManga)
            .subscribeToList()
    }

    override suspend fun getDuplicateLibraryManga(id: Long, title: String): List<MangaWithChapterCount> {
        return database.mangaQueries
            .getDuplicateLibraryManga(id, title, MangaMapper::mapMangaWithChapterCount)
            .awaitAsList()
    }

    override suspend fun getUpcomingManga(
        statuses: Set<MangaStatus>,
        excludedCategories: List<Long>,
        includedCategories: List<Long>,
    ): Flow<List<Manga>> {
        val timeZone = TimeZone.currentSystemDefault()
        val startOfDay = Clock.System.now().toLocalDateTime(timeZone).date.atStartOfDayIn(timeZone)
        // P20-PERF-02: bounded window (12 months) instead of all future
        val endOfWindow = startOfDay + 366.days
        return database.mangaQueries
            .getUpcomingManga(
                startOfDay = startOfDay,
                endOfWindow = endOfWindow,
                statuses = statuses,
                includedEmpty = includedCategories.isEmpty(),
                includedCategories = includedCategories,
                excludedEmpty = excludedCategories.isEmpty(),
                excludedCategories = excludedCategories,
                mapper = MangaMapper::mapManga,
            )
            .subscribeToList()
    }

    override suspend fun resetViewerFlags(): Boolean {
        return try {
            database.mangaQueries.resetViewerFlags()
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    override suspend fun deleteNonLibraryManga(
        sourceIds: List<Long>,
        keepReadManga: Boolean,
    ) /* SY --> */: List<RemovedManga> /* SY <-- */ {
        // SY -->
        return database.mangaQueries
            .deleteNonLibraryManga(sourceIds, keepReadManga.toLong()) { sourceId, url, lastModifiedAtSeconds ->
                RemovedManga(MangaTombstoneKey(sourceId, url), lastModifiedAtSeconds)
            }
            .awaitAsList()
        // SY <--
    }

    // SY -->
    override suspend fun getNonLibraryMangaDeletionCandidates(
        sourceIds: List<Long>,
        keepReadManga: Boolean,
    ): List<RemovedManga> {
        if (sourceIds.isEmpty()) return emptyList()
        return database.mangaQueries
            .selectNonLibraryMangaDeletionCandidates(sourceIds, keepReadManga.toLong()) { sourceId, url, lastModifiedAtSeconds ->
                RemovedManga(MangaTombstoneKey(sourceId, url), lastModifiedAtSeconds)
            }
            .awaitAsList()
    }

    override suspend fun getRemovedMangaByIds(ids: Collection<Long>): List<RemovedManga> {
        if (ids.isEmpty()) return emptyList()
        return database.mangaQueries
            .selectRemovedMangaByIds(ids) { sourceId, url, lastModifiedAtSeconds ->
                RemovedManga(MangaTombstoneKey(sourceId, url), lastModifiedAtSeconds)
            }
            .awaitAsList()
    }

    // Item 4/P2: retention for the library_removal sync log — see the query comment in manga.sq
    // for the exact safety conditions. The count is read just before the delete; the conditions of
    // both statements are identical so the two numbers agree in the worker's single-writer context.
    override suspend fun trimOldLibraryRemovals(cutoffSeconds: Long, consumedBeforeSeconds: Long): Long {
        val removed = database.mangaQueries
            .countOldLibraryRemovals(cutoffSeconds = cutoffSeconds, consumedBeforeSeconds = consumedBeforeSeconds)
            .awaitAsOne()
        database.mangaQueries.trimOldLibraryRemovals(cutoffSeconds = cutoffSeconds, consumedBeforeSeconds = consumedBeforeSeconds)
        return removed
    }

    override suspend fun getStaleNonLibraryMangaCandidates(
        cutoffSeconds: Long,
        cutoffMillis: Long,
    ): List<StaleMangaCandidate> {
        return database.mangaQueries
            .selectStaleNonLibraryMangaCandidates(
                cutoffSeconds = cutoffSeconds,
                cutoffMillis = cutoffMillis,
            ) { id, sourceId, remoteUrl, remoteTitle ->
                StaleMangaCandidate(id, sourceId, remoteUrl, remoteTitle)
            }
            .awaitAsList()
    }

    override suspend fun deleteStaleNonLibraryManga(
        cutoffSeconds: Long,
        cutoffMillis: Long,
        onlyIds: Collection<Long>,
    ): List<RemovedManga> {
        if (onlyIds.isEmpty()) return emptyList()
        return onlyIds.chunked(500).flatMap { chunk ->
            database.mangaQueries
                .deleteStaleNonLibraryManga(
                    ids = chunk,
                    cutoffSeconds = cutoffSeconds,
                    cutoffMillis = cutoffMillis,
                ) { sourceId, url, lastModifiedAtSeconds ->
                    RemovedManga(MangaTombstoneKey(sourceId, url), lastModifiedAtSeconds)
                }
                .awaitAsList()
        }
    }

    override suspend fun countStaleNonLibraryManga(cutoffSeconds: Long, cutoffMillis: Long): Long {
        return database.mangaQueries
            .countStaleNonLibraryManga(cutoffSeconds = cutoffSeconds, cutoffMillis = cutoffMillis)
            .awaitAsOne()
    }
    // SY <--

    override suspend fun setMangaCategories(mangaId: Long, categoryIds: List<Long>) {
        // BK18-02: identical assignment must not inflate sync version.
        val current = database.manga_categoryQueries.getCategoryIdsByMangaId(mangaId).awaitAsList()
        if (current.toSet() == categoryIds.toSet()) return
        database.transaction {
            // Diff instead of delete-all/reinsert: unchanged assignments keep
            // their rows and don't fire version-bump triggers.
            val current = database.manga_categoryQueries
                .getCategoryIdsByMangaId(mangaId).executeAsList().toSet()
            val target = categoryIds.toSet()
            (current - target).forEach { categoryId ->
                database.manga_categoryQueries.deleteMangaCategory(mangaId, categoryId)
            }
            (target - current).forEach { categoryId ->
                database.manga_categoryQueries.insert(mangaId = mangaId, categoryId = categoryId)
            }
        }
    }

    override suspend fun getExcludedScanlators(mangaId: Long): Set<String> {
        return database.excluded_scanlatorQueries
            .getExcludedScanlatorsByMangaId(mangaId)
            .awaitAsList()
            .toSet()
    }

    override suspend fun getExcludedScanlatorsByMangaIds(mangaIds: List<Long>): Map<Long, List<String>> {
        return database.excluded_scanlatorQueries
            .getExcludedScanlatorsByMangaIds(mangaIds)
            .awaitAsList()
            .groupBy({ it.manga_id }, { it.scanlator })
    }

    override fun getExcludedScanlatorsAsFlow(mangaId: Long): Flow<Set<String>> {
        return database.excluded_scanlatorQueries
            .getExcludedScanlatorsByMangaId(mangaId)
            .subscribeToList()
            .map { it.toSet() }
    }

    override suspend fun setExcludedScanlators(mangaId: Long, excludedScanlators: Set<String>) {
        database.transaction {
            val current = database.excluded_scanlatorQueries
                .getExcludedScanlatorsByMangaId(mangaId)
                .awaitAsList()
                .toSet()
            excludedScanlators.minus(current).forEach { scanlator ->
                database.excluded_scanlatorQueries.insert(mangaId, scanlator)
            }
            val toRemove = current.minus(excludedScanlators)
            // An empty delete still tells every chapter query to run again
            if (toRemove.isNotEmpty()) {
                database.excluded_scanlatorQueries.remove(mangaId, toRemove)
            }
        }
    }

    override suspend fun update(update: MangaUpdate): Boolean {
        return try {
            partialUpdate(update)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    override suspend fun updateAll(mangaUpdates: List<MangaUpdate>): Boolean {
        return try {
            partialUpdate(*mangaUpdates.toTypedArray())
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    override suspend fun insertNetworkManga(manga: List<Manga>): List<Manga> {
        val inserted = database.transactionWithResult {
            manga.map {
                database.mangaQueries.insertNetworkManga(
                    sourceId = it.source,
                    remoteUrl = it.url,
                    // SY -->
                    remoteArtist = it.ogArtist,
                    remoteAuthor = it.ogAuthor,
                    remoteDescription = it.ogDescription,
                    remoteGenre = it.ogGenre,
                    remoteTitle = it.ogTitle,
                    remoteStatus = MangaStatus.fromCode(it.ogStatus.toInt()),
                    remoteCover = it.ogThumbnailUrl,
                    // SY <--
                    userFavoriteAt = it.favoriteAt,
                    stateChapterLastUpdate = it.lastUpdate,
                    stateChapterNextUpdate = it.nextUpdate,
                    stateChapterFetchInterval = it.fetchInterval.toLong(),
                    stateInitialized = it.initialized,
                    userReaderFlags = it.viewerFlags,
                    userChapterFlags = it.chapterFlags,
                    stateCoverLastModified = it.coverLastModified,
                    remoteUpdateStrategy = it.updateStrategy,
                    remoteMemo = it.memo,
                    remoteAltTitles = it.altTitles,
                    remoteBanner = it.banner,
                    remoteLanguage = it.language,
                    remoteContentRating = it.contentRating,
                    remoteRating = it.rating,
                    remoteReadingMode = it.preferredReadingMode?.code?.toLong(),
                    remoteOriginalLanguage = it.originalLanguage,
                    remoteExternalLinks = it.externalLinks,
                    remoteExtraInfo = it.extraInfo,
                    remoteTrackers = it.trackers,
                    remoteStats = it.stats,
                    // SY -->
                    stateVersion = it.version,
                    updateTitle = it.ogTitle.isNotBlank(),
                    updateCover = !it.ogThumbnailUrl.isNullOrBlank(),
                    // SY <--
                    updateDetails = it.initialized,
                    mapper = MangaMapper::mapManga,
                )
                    .awaitAsOne()
            }
        }
        if (inserted.isEmpty()) return inserted
        val viaMerge = database.mergedQueries
            .selectInLibraryViaMergeIds(inserted.map { it.id })
            .awaitAsList()
            .toSet()
        return if (viaMerge.isEmpty()) {
            inserted
        } else {
            inserted.map { if (it.id in viaMerge && !it.favorite) it.copy(inLibraryViaMerge = true) else it }
        }
    }

    override suspend fun updateRemote(update: MangaRemoteUpdate): Boolean {
        return try {
            database.mangaQueries.updateRemote(
                remoteArtist = update.artist,
                remoteAuthor = update.author,
                remoteDescription = update.description,
                remoteGenre = update.genre,
                remoteTitle = update.title,
                remoteStatus = update.status,
                remoteCover = update.thumbnailUrl,
                stateInitialized = update.initialized,
                stateCoverLastModified = update.coverLastModified,
                remoteUpdateStrategy = update.updateStrategy,
                remoteMemo = update.memo,
                remoteAltTitles = update.altTitles,
                remoteBanner = update.banner,
                remoteLanguage = update.language,
                remoteContentRating = update.contentRating,
                remoteRating = update.rating,
                remoteReadingMode = update.preferredReadingMode?.code?.toLong(),
                remoteOriginalLanguage = update.originalLanguage,
                remoteExternalLinks = update.externalLinks,
                remoteExtraInfo = update.extraInfo,
                remoteTrackers = update.trackers,
                remoteStats = update.stats,
                id = update.id,
            ).awaitAsOneOrNull() != null
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    private suspend fun partialUpdate(vararg mangaUpdates: MangaUpdate): Boolean {
        var allUpdated = true
        database.transaction {
            mangaUpdates.forEach { value ->
                with(value) {
                    val updated = database.mangaQueries.update(
                        userFavoriteAtSet = isSet(::favoriteAt),
                        userFavoriteAt = favoriteAt,
                        stateChapterLastUpdate = lastUpdate,
                        stateChapterNextUpdate = nextUpdate,
                        stateChapterFetchInterval = fetchInterval?.toLong(),
                        userReaderFlags = viewerFlags,
                        userChapterFlags = chapterFlags,
                        stateCoverLastModified = coverLastModified,
                        id = id,
                        userNotes = notes,
                        // SY -->
                        remoteUrl = url,
                        remoteMemo = memo,
                        // SY <--
                    ).awaitAsOneOrNull()
                    if (updated == null) allUpdated = false
                }
            }
        }
        return allUpdated
    }

    // SY -->
    override suspend fun getMangaBySourceId(sourceId: Long): List<Manga> {
        return database.mangaQueries
            .getBySource(sourceId, MangaMapper::mapManga)
            .awaitAsList()
    }

    override suspend fun getAll(): List<Manga> {
        return database.mangaQueries
            .getAll(MangaMapper::mapManga)
            .awaitAsList()
    }

    override suspend fun deleteManga(mangaId: Long) {
        database.mangaQueries.deleteById(id = mangaId)
    }

    override suspend fun getReadMangaNotInLibraryView(): List<LibraryManga> {
        return getLibraryQuery(
            driver,
            "M.user_favorite_at IS NULL AND C.readCount != 0",
            restrictToLibrary = false,
        )
            .awaitAsList()
            .map(MangaMapper::mapLibraryView)
    }

    override suspend fun getMangasToSync(removedSince: Long, includeReadEntries: Boolean): List<Manga> {
        return database.mangaQueries
            .getMangasToSync(removedSince, includeReadEntries, MangaMapper::mapManga)
            .awaitAsList()
    }

    override suspend fun getMangasModifiedSince(since: Long, includeReadEntries: Boolean): List<Manga> {
        return database.mangaQueries
            .getMangasModifiedSince(includeReadEntries, since, MangaMapper::mapManga)
            .awaitAsList()
    }

    override suspend fun resetIsSyncing() {
        database.mangaQueries.resetIsSyncing()
    }

    override suspend fun raiseVersions(categorized: Boolean, tracked: Boolean, customized: Boolean) {
        database.transaction {
            if (categorized) database.mangaQueries.raiseVersionOfCategorized()
            if (tracked) database.mangaQueries.raiseVersionOfTracked()
            if (customized) database.mangaQueries.raiseVersionOfCustomized()
        }
    }

    override suspend fun updateUserInfo(
        mangaId: Long,
        title: String?,
        author: String?,
        artist: String?,
        thumbnailUrl: String?,
        description: String?,
        genre: List<String>?,
        status: Long?,
    ) {
        updateUserInfoAll(
            listOf(
                MangaUserInfoUpdate(mangaId, title, author, artist, thumbnailUrl, description, genre, status),
            ),
        )
    }

    override suspend fun updateUserInfoAll(updates: List<MangaUserInfoUpdate>) {
        database.transaction {
            updates.forEach { update ->
                database.mangaQueries.updateUserInfo(
                    userTitle = update.title,
                    userAuthor = update.author,
                    userArtist = update.artist,
                    userThumbnailUrl = update.thumbnailUrl,
                    userDescription = update.description,
                    userGenre = update.genre,
                    userStatus = update.status,
                    id = update.id,
                )
            }
        }
    }

    override suspend fun getExhFavoriteMangaWithMetadata(): List<Manga> {
        return (
            database.mangaQueries.getFavoriteBySourceId(EH_SOURCE_ID, MangaMapper::mapManga).awaitAsList() +
                database.mangaQueries.getFavoriteBySourceId(EXH_SOURCE_ID, MangaMapper::mapManga).awaitAsList()
            )
            .filter { it.memo.syMetadata() != null }
    }
    // SY <--
}
