package mihon.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.all.EHentai
import eu.kanade.tachiyomi.source.online.all.MergedSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.domain.manga.model.toDomain
import mihon.domain.source.models.RemoteMangaUpdate
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import kotlin.time.Clock
import kotlin.time.Instant

@Inject
class UpdateMangaFromRemote(
    private val sourceManager: SourceManager,
    private val chapterRepository: ChapterRepository,
    private val mangaRepository: MangaRepository,
    private val syncChaptersWithSource: SyncChaptersWithSource,
    private val coverCache: CoverCache,
    private val libraryPreferences: LibraryPreferences,
    private val downloadManager: DownloadManager,
) {
    suspend operator fun invoke(
        manga: Manga,
        updateDetails: Boolean = false,
        updateChapters: Boolean = false,
        manualFetch: Boolean = false,
        fetchWindow: ClosedRange<Instant>? = null,
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ): Result<RemoteMangaUpdate> {
        val source = sourceManager.getOrStub(manga.source)
        return invoke(
            source = source,
            manga = manga,
            updateDetails = updateDetails,
            updateChapters = updateChapters,
            manualFetch = manualFetch,
            fetchWindow = fetchWindow,
            // SY -->
            throttleFunc = throttleFunc,
            // SY <--
        )
    }

    suspend operator fun invoke(
        source: Source,
        manga: Manga,
        updateDetails: Boolean = false,
        updateChapters: Boolean = false,
        manualFetch: Boolean = false,
        fetchWindow: ClosedRange<Instant>? = null,
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ): Result<RemoteMangaUpdate> = withContext(Dispatchers.IO) {
        try {
            val chapters = chapterRepository.getChapterByMangaId(manga.id)
                .sortedBy { it.sourceOrder }
            // SY -->
            // fetchDetails used to be hardcoded to true, so every automatic update fetched
            // two pages per manga (details + chapter list) even when the caller asked for
            // chapters only (autoUpdateMetadata is off by default) and the details result
            // was effectively discarded. The flag now reaches the source as requested and
            // nothing is written for the unrequested side (see the coroutineScope below);
            // a manual refresh (manualFetch) always implies details.
            val fetchDetails = updateDetails || manualFetch
            val update = if (source is EHentai) {
                source.getMangaUpdate(
                    manga = manga.toSManga(),
                    chapters = chapters.map(Chapter::toSChapter),
                    fetchDetails = fetchDetails,
                    fetchChapters = updateChapters,
                    throttleFunc = throttleFunc,
                )
            } else {
                source.getMangaUpdate(
                    manga = manga.toSManga(),
                    chapters = chapters.map(Chapter::toSChapter),
                    fetchDetails = fetchDetails,
                    fetchChapters = updateChapters,
                )
            }
            // SY <--
            val newChapters = coroutineScope {
                // SY -->
                // Details-only updates must not evaluate chapters() at all:
                // sources may throw (or fetch) there, and syncing an
                // unrequested chapter list failed details-only migration
                // with NoChaptersException (API5-02).
                val sourceChapters = if (updateChapters) async { update.chapters() } else null
                // SY <--
                // SY -->
                // Only a details fetch that was actually requested writes the manga row.
                // When the caller asked for chapters only (autoUpdateMetadata is off by
                // default) the row is left completely alone. Writing the unrequested
                // side back was not neutral either: it rewrote the stale input and, worse,
                // flipped `initialized` to true on manga that were never actually fetched,
                // so their details screen would never load them.
                val language = if (fetchDetails) {
                    val remoteManga = update.manga()
                    val lang = (remoteManga.language?.takeIf { it.isNotEmpty() } ?: source.language).lowercase()
                    awaitUpdateFromSource(manga, remoteManga, lang, manualFetch)
                    lang
                } else {
                    (manga.language?.takeIf { it.isNotEmpty() } ?: source.language).lowercase()
                }
                if (!updateChapters) {
                    // SY -->
                    emptyList()
                    // SY <--
                } else if (source is MergedSource) {
                    source.fetchChaptersAndSync(manga.copy(language = language), downloadChapters = manualFetch)
                } else {
                    // SY <--
                    syncChaptersWithSource.await(
                        rawSourceChapters = sourceChapters!!.await(),
                        manga = manga.copy(language = language),
                        source = source,
                        manualFetch = manualFetch,
                        fetchWindow = fetchWindow,
                    )
                    // SY -->
                }
                // SY <--
            }
            val updatedManga = mangaRepository.getMangaById(manga.id)

            Result.success(RemoteMangaUpdate(manga = updatedManga, newChapters = newChapters))
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            Result.failure(e)
        }
    }

    private suspend fun awaitUpdateFromSource(
        localManga: Manga,
        remoteManga: SManga,
        language: String,
        manualFetch: Boolean,
    ): Boolean {
        val remoteTitle = remoteManga.title

        // if the manga isn't a favorite (or 'update titles' preference is enabled), set its title from source and update in db
        val title =
            if (remoteTitle.isNotEmpty() && (!localManga.favorite || libraryPreferences.updateMangaTitles.get())) {
                remoteTitle
            } else {
                null
            }

        val coverLastModified = when {
            // Never refresh covers if the url is empty to avoid "losing" existing covers
            remoteManga.thumbnail_url.isNullOrEmpty() -> null
            !manualFetch && localManga.thumbnailUrl == remoteManga.thumbnail_url -> null
            localManga.isLocal() -> Clock.System.now()
            localManga.hasCustomCover(coverCache) -> null
            // The cached cover is NOT deleted here: bumping coverLastModified
            // makes the fetcher revalidate, and it keeps serving the old
            // file when the refresh fails instead of leaving no cover.
            else -> Clock.System.now()
        }

        val thumbnailUrl = remoteManga.thumbnail_url?.takeIf { it.isNotEmpty() }

        val success = mangaRepository.updateRemote(
            MangaRemoteUpdate(
                id = localManga.id,
                title = title,
                coverLastModified = coverLastModified,
                author = remoteManga.author,
                artist = remoteManga.artist,
                description = remoteManga.description,
                genre = remoteManga.genres.ifEmpty { null },
                thumbnailUrl = thumbnailUrl,
                altTitles = remoteManga.altTitles,
                banner = remoteManga.banner?.takeIf { it.isNotEmpty() },
                language = language,
                contentRating = remoteManga.contentRating?.toDomain(),
                rating = remoteManga.rating?.toDomain(),
                preferredReadingMode = remoteManga.readingMode?.toDomain(),
                originalLanguage = remoteManga.originalLanguage?.ifEmpty { null }?.lowercase(),
                externalLinks = remoteManga.externalLinks.toDomain(),
                extraInfo = remoteManga.extraInfo.toDomain(),
                trackers = remoteManga.trackers.toDomain(),
                stats = remoteManga.stats.toDomain(),
                status = MangaStatus.fromCode(remoteManga.status),
                updateStrategy = remoteManga.update_strategy,
                initialized = true,
                memo = remoteManga.memo,
            ),
        )
        if (success && title != null) {
            downloadManager.renameManga(localManga, title)
        }
        return success
    }
}
