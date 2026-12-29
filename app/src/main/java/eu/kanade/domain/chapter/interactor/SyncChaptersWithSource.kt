package eu.kanade.domain.chapter.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.model.copyFromSChapter
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.sync.chapterTombstoneKey
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.source.isEhBasedManga
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import tachiyomi.data.chapter.ChapterSanitizer
import tachiyomi.domain.chapter.interactor.ShouldUpdateDbChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterRemoteUpdate
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.source.local.isLocal
import java.util.TreeSet
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

@Inject
class SyncChaptersWithSource(
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val chapterRepository: ChapterRepository,
    private val shouldUpdateDbChapter: ShouldUpdateDbChapter,
    private val updateManga: UpdateManga,
    private val getExcludedScanlators: GetExcludedScanlators,
    private val libraryPreferences: LibraryPreferences,
    // SY -->
    private val syncPreferences: SyncPreferences,
    private val mangaMergeRepository: MangaMergeRepository,
    private val upsertHistory: UpsertHistory,
    private val historyRepository: HistoryRepository,
    // SY <--
) {

    /**
     * Method to synchronize db chapters with source ones
     *
     * @param rawSourceChapters the chapters from the source.
     * @param manga the manga the chapters belong to.
     * @param source the source the manga belongs to.
     * @return Newly added chapters
     */
    suspend fun await(
        rawSourceChapters: List<SChapter>,
        manga: Manga,
        source: Source,
        manualFetch: Boolean = false,
        fetchWindow: ClosedRange<Instant>? = null,
    ): List<Chapter> {
        if (rawSourceChapters.isEmpty() && !source.isLocal()) {
            throw NoChaptersException()
        }

        val timeZone = TimeZone.currentSystemDefault()
        val now = Clock.System.now().toLocalDateTime(timeZone)
        val nowInstant = now.toInstant(timeZone)

        val sourceChapters = rawSourceChapters
            .distinctBy { it.url }
            .mapIndexed { i, sChapter ->
                Chapter.create()
                    .copyFromSChapter(sChapter)
                    .copy(name = with(ChapterSanitizer) { sChapter.name.sanitize(manga.title) })
                    .copy(
                        mangaId = manga.id,
                        sourceOrder = i.toLong(),
                        language = sChapter.language?.ifEmpty { null }?.lowercase() ?: manga.language,
                    )
            }

        val dbChapters = chapterRepository.getChapterByMangaId(manga.id)
        val dbChaptersByUrl = dbChapters.associateBy { it.url }

        val newChapters = mutableListOf<Chapter>()
        val updatedChapters = mutableListOf<ChapterRemoteUpdate>()
        val sourceUrls = mutableSetOf<String>()

        // Used to not set upload date of older chapters
        // to a higher value than newer chapters
        var maxSeenUploadDate: Instant? = null

        // P22-API-09: prepareNewChapter's contract is "before a NEW chapter
        // is inserted". Calling it for every chapter on every sync let a
        // non-idempotent override rewrite existing metadata repeatedly, and
        // a url mutation landed after dedup, breaking the DB key. Only new
        // chapters are prepared, and the url is restored afterwards.
        val preparedChapters = if (source is HttpSource) {
            val sManga = manga.toSManga()
            sourceChapters.map { chapter ->
                if (chapter.url in dbChaptersByUrl) {
                    chapter
                } else {
                    val sChapter = chapter.toSChapter()
                    @Suppress("DEPRECATION")
                    source.prepareNewChapter(sChapter, sManga)
                    sChapter.url = chapter.url
                    chapter.copyFromSChapter(sChapter)
                }
            }
        } else {
            sourceChapters
        }

        // Recognize chapter numbers, from the whole list since names alone don't always tell.
        val recognizedChapters = preparedChapters
            .zip(ChapterRecognition.parseChapterNumbers(manga.title, preparedChapters)) { chapter, numbering ->
                // Only "nan" is recognized; a null number or volume stays unnumbered
                chapter.copy(
                    volume = chapter.volume?.let { numbering.volume },
                    number = chapter.number?.let { numbering.chapter },
                )
            }

        // P26-601: stable sourceOrder. Existing chapters keep their DB order (a new
        // chapter on top gets a smaller, negative-going order) instead of shifting
        // every old chapter by one and UPDATE-ing the whole catalogue. Only a new
        // chapter squeezed between two existing ones with no gap renumbers.
        val stableOrders = stableSourceOrders(recognizedChapters.map { dbChaptersByUrl[it.url]?.sourceOrder })
        val orderedChapters = recognizedChapters.mapIndexed { i, chapter ->
            if (chapter.sourceOrder == stableOrders[i]) chapter else chapter.copy(sourceOrder = stableOrders[i])
        }

        for (chapter in orderedChapters) {
            if (!sourceUrls.add(chapter.url)) continue

            val dbChapter = dbChaptersByUrl[chapter.url]

            if (dbChapter == null) {
                // P20-FEED-03: future upload dates clamp to now, never inherited
                val clamped = chapter.dateUpload?.let { minOf(it, nowInstant) }
                val toAddChapter = if (clamped == null) {
                    chapter.copy(dateUpload = maxSeenUploadDate ?: nowInstant)
                } else {
                    maxSeenUploadDate = listOfNotNull(maxSeenUploadDate, clamped).maxOrNull()
                    chapter.copy(dateUpload = clamped)
                }
                newChapters.add(toAddChapter)
            } else {
                if (shouldUpdateDbChapter.await(dbChapter, chapter)) {
                    val shouldRenameChapter = downloadProvider.isChapterDirNameChanged(dbChapter, chapter) &&
                        downloadManager.isChapterDownloaded(
                            dbChapter.name,
                            dbChapter.scanlator,
                            dbChapter.url,
                            /* SY --> */ manga.ogTitle /* SY <-- */,
                            manga.source,
                            manga.url,
                        )

                    if (shouldRenameChapter) {
                        downloadManager.renameChapter(source, manga, dbChapter, chapter)
                    }

                    updatedChapters.add(
                        ChapterRemoteUpdate(
                            id = dbChapter.id,
                            name = chapter.name,
                            volume = chapter.volume,
                            number = chapter.number,
                            scanlators = chapter.scanlators,
                            language = chapter.language,
                            contentAccess = chapter.contentAccess,
                            note = chapter.note,
                            thumbnail = chapter.thumbnail,
                            stats = chapter.stats,
                            hasMusic = chapter.hasMusic,
                            sourceOrder = chapter.sourceOrder,
                            dateUpload = chapter.dateUpload?.let { minOf(it, nowInstant) },
                            memo = chapter.memo,
                        ),
                    )
                }
            }
        }

        val missingChapters = dbChapters.filterNot { it.url in sourceUrls }

        // A source answering with a partial list (pagination break, truncated
        // response) must not wipe the database chapters and reading history
        // that the missing entries carry. Automatic updates refuse a list
        // that drops most of a large catalogue; a manual refresh is the
        // user's explicit override.
        if (isPartialChapterList(dbChapters.size, sourceUrls.size, missingChapters.size, manualFetch)) {
            throw IllegalStateException(
                "Source returned ${sourceUrls.size} chapters for a manga with " +
                    "${dbChapters.size} known chapters; refusing to delete " +
                    "${missingChapters.size} chapters from a partial list",
            )
        }

        // Chapters the source stopped listing but that carry user data — a
        // bookmark or a finished download — are kept instead of deleted, so
        // bookmark, reading position, history and the download survive until
        // the source lists them again (or the user removes both).
        val removedChapters = missingChapters.filterNot { chapter ->
            chapter.bookmark || downloadManager.isChapterDownloaded(
                chapter.name,
                chapter.scanlator,
                chapter.url,
                /* SY --> */ manga.ogTitle /* SY <-- */,
                manga.source,
                manga.url,
            )
        }

        // The source no longer lists these, so their queued downloads could only fail
        removedChapters.mapNotNull { downloadManager.getQueuedDownloadOrNull(it.id) }
            .takeIf { it.isNotEmpty() }
            ?.let { downloadManager.cancelQueuedDownloads(it) }

        // Return if there's nothing to add, delete, or update to avoid unnecessary db transactions.
        if (newChapters.isEmpty() && removedChapters.isEmpty() && updatedChapters.isEmpty()) {
            val isNextUpdateBeforeWindow = fetchWindow != null &&
                manga.nextUpdate.let { it == null || it < fetchWindow.start }
            if (manualFetch || manga.fetchInterval == 0 || isNextUpdateBeforeWindow) {
                updateManga.awaitUpdateFetchInterval(
                    manga,
                    timeZone,
                    now,
                    fetchWindow,
                )
            }
            return emptyList()
        }

        val changedOrDuplicateReadUrls = mutableSetOf<String>()

        val deletedChapterNumbers = TreeSet<Double>()
        val deletedReadChapterNumbers = TreeSet<Double>()
        val deletedBookmarkedChapterNumbers = TreeSet<Double>()

        val readChapterNumbers = dbChapters
            .asSequence()
            .filter { it.read && it.isRecognizedNumber }
            .map { it.chapterNumber }
            .toSet()

        removedChapters.forEach { chapter ->
            if (chapter.read) deletedReadChapterNumbers.add(chapter.chapterNumber)
            if (chapter.bookmark) deletedBookmarkedChapterNumbers.add(chapter.chapterNumber)
            deletedChapterNumbers.add(chapter.chapterNumber)
        }

        val deletedChapterNumberDateFetchMap = removedChapters.sortedByDescending { it.dateFetch }
            .associate { it.chapterNumber to it.dateFetch }

        // Reading position of a chapter that comes back under a new URL
        val deletedChapterNumberLastPageMap = removedChapters
            .filter { it.isRecognizedNumber && it.lastPageRead > 0 }
            .groupBy { it.chapterNumber }
            .mapValues { (_, chapters) -> chapters.maxOf { it.lastPageRead } }

        val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead.get()
            .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_NEW)

        // Date fetch is set in such a way that the upper ones will have bigger value than the lower ones
        // Sources MUST return the chapters from most to less recent, which is common.
        // P26-705: anchor in the past (newest = now), never tomorrow.
        val toAdd = newChapters.mapIndexed { index, toAddItem ->
            var chapter = toAddItem.copy(dateFetch = nowInstant - index.milliseconds)

            if (chapter.chapterNumber in readChapterNumbers && markDuplicateAsRead) {
                changedOrDuplicateReadUrls.add(chapter.url)
                chapter = chapter.copy(read = true)
            }

            if (!chapter.isRecognizedNumber || chapter.chapterNumber !in deletedChapterNumbers) return@mapNotNull chapter

            chapter = chapter.copy(
                read = chapter.chapterNumber in deletedReadChapterNumbers,
                bookmark = chapter.chapterNumber in deletedBookmarkedChapterNumbers,
                lastPageRead = maxOf(
                    chapter.lastPageRead,
                    deletedChapterNumberLastPageMap[chapter.chapterNumber] ?: 0,
                ),
            )

            // Try to to use the fetch date of the original entry to not pollute 'Updates' tab
            deletedChapterNumberDateFetchMap[chapter.chapterNumber]?.let {
                chapter = chapter.copy(dateFetch = it)
            }

            changedOrDuplicateReadUrls.add(chapter.url)

            chapter
        }

        // SY --> (carry read state over from another entry's read chapter)
        val mergeReadStates = mangaMergeRepository.getMergeSettingsByEntry(manga.id)
            ?.takeIf { it.copyReadState }
            ?.let { settings ->
                mangaMergeRepository.getMergeReadStates(settings.mangaId).associateBy { it.chapterNumber }
            }
            .orEmpty()
        val inheritedReadUrls = mutableSetOf<String>()
        var chaptersToAdd = toAdd.map { chapter ->
            if (chapter.read || !chapter.isRecognizedNumber || chapter.chapterNumber !in mergeReadStates) {
                chapter
            } else {
                inheritedReadUrls.add(chapter.url)
                changedOrDuplicateReadUrls.add(chapter.url)
                chapter.copy(read = true)
            }
        }
        // SY <--

        // SY --> (carry over reading progress)
        if (manga.isEhBasedManga()) {
            val finalAdded = chaptersToAdd.filterNot { it.url in changedOrDuplicateReadUrls }
            if (finalAdded.isNotEmpty()) {
                val max = dbChapters.maxOfOrNull { it.lastPageRead }
                if (max != null && max > 0) {
                    chaptersToAdd = chaptersToAdd.map {
                        if (it.url !in changedOrDuplicateReadUrls) {
                            it.copy(lastPageRead = max)
                        } else {
                            it
                        }
                    }
                }
            }
        }
        // SY <--

        // A chapter that returns under a new URL keeps its download: rename
        // the folder/archive from the removed entry to the new one instead
        // of leaving it orphaned for cleanup to delete. History rows of the
        // removed entries are captured now, before the delete cascades.
        val removedByNumber = removedChapters
            .filter { it.isRecognizedNumber }
            .groupBy { it.chapterNumber }
        val historyByChapterId = if (removedChapters.isEmpty()) {
            emptyMap()
        } else {
            historyRepository.getHistoryByMangaId(manga.id).associateBy { it.chapterId }
        }
        val inheritedHistoryByUrl = mutableMapOf<String, HistoryUpdate>()
        for (newChapter in chaptersToAdd) {
            if (!newChapter.isRecognizedNumber) continue
            val predecessors = removedByNumber[newChapter.chapterNumber].orEmpty()
            if (predecessors.isEmpty()) continue
            val downloadedPredecessor = predecessors.firstOrNull { predecessor ->
                downloadManager.isChapterDownloaded(
                    predecessor.name,
                    predecessor.scanlator,
                    predecessor.url,
                    /* SY --> */ manga.ogTitle /* SY <-- */,
                    manga.source,
                    manga.url,
                )
            }
            if (downloadedPredecessor != null &&
                !downloadManager.isChapterDownloaded(
                    newChapter.name,
                    newChapter.scanlator,
                    newChapter.url,
                    /* SY --> */ manga.ogTitle /* SY <-- */,
                    manga.source,
                    manga.url,
                )
            ) {
                downloadManager.renameChapter(source, manga, downloadedPredecessor, newChapter)
            }
            predecessors.mapNotNull { historyByChapterId[it.id] }
                .filter { it.readAt != null }
                .maxByOrNull { it.readAt!! }
                ?.let { history ->
                    inheritedHistoryByUrl[newChapter.url] = HistoryUpdate(
                        chapterId = -1,
                        readAt = history.readAt!!,
                        sessionReadDuration = history.readDuration.coerceAtLeast(0),
                    )
                }
        }

        // SY -->
        val tombstoneKey = { chapter: Chapter -> chapterTombstoneKey(manga.source, manga.url, chapter.url) }
        // SY <--
        val added = chapterRepository.updateFromRemote(
            removedIds = removedChapters.map { it.id },
            added = /* SY --> */ chaptersToAdd /* SY <-- */,
            updated = updatedChapters,
        )
        // SY -->
        // P18-102: only tombstone once the DB delete actually succeeded,
        // otherwise a failed update tombstones chapters still present.
        syncPreferences.rememberDeletedChapters(removedChapters.map(tombstoneKey))
        syncPreferences.forgetDeletedChapters(added.map(tombstoneKey))
        if (inheritedHistoryByUrl.isNotEmpty()) {
            val inheritedHistory = added.mapNotNull { chapter ->
                inheritedHistoryByUrl[chapter.url]?.copy(chapterId = chapter.id)
            }
            if (inheritedHistory.isNotEmpty()) {
                upsertHistory.awaitAll(inheritedHistory)
            }
        }
        if (inheritedReadUrls.isNotEmpty()) {
            val inheritedHistory = added.mapNotNull { chapter ->
                if (chapter.url in inheritedReadUrls) {
                    mergeReadStates[chapter.chapterNumber]?.readAt?.let { readAt ->
                        HistoryUpdate(
                            chapterId = chapter.id,
                            readAt = readAt,
                            sessionReadDuration = 0,
                        )
                    }
                } else {
                    null
                }
            }
            if (inheritedHistory.isNotEmpty()) {
                upsertHistory.awaitAll(inheritedHistory)
            }
        }
        // SY <--
        val excludedScanlators = getExcludedScanlators.await(manga.id).toHashSet()
        fun Chapter.isExcluded(): Boolean {
            // No scanlator is shown as "Unknown"; excluding it must match too.
            val effective = scanlators.ifEmpty { listOf("") }
            return effective.all { it in excludedScanlators || (it.isEmpty() && "Unknown" in excludedScanlators) }
        }

        // A first fetch lists the back catalogue, and chapters coming back under a deleted number were out already
        val foundRelease = dbChapters.isNotEmpty() &&
            /* SY --> */ chaptersToAdd /* SY <-- */.any { chapter ->
                !chapter.isExcluded() &&
                    !(chapter.isRecognizedNumber && chapter.chapterNumber in deletedChapterNumbers)
            }

        // Set this manga as updated since chapters were changed
        // Note that last_update actually represents last time the chapter list changed at all
        updateManga.awaitUpdateFetchIntervalAndLastUpdate(manga, timeZone, now, fetchWindow, foundRelease)

        return added.filterNot { it.url in changedOrDuplicateReadUrls || it.isExcluded() }
    }
}

/**
 * A chapter list is treated as partial when an automatic update would delete
 * more than half of a large known catalogue at once. Small catalogues and
 * manual refreshes are exempt: there a mass removal can be real, and the
 * user asked for it explicitly.
 */
internal fun isPartialChapterList(
    dbChapterCount: Int,
    sourceChapterCount: Int,
    removedChapterCount: Int,
    manualFetch: Boolean,
): Boolean {
    if (manualFetch || dbChapterCount < 20) return false
    return removedChapterCount > dbChapterCount / 2 && sourceChapterCount < dbChapterCount / 2
}

/**
 * P26-601: orders for a newest-first source list given each chapter's existing DB
 * order (null = new). Existing orders are preserved; new chapters above the first
 * existing one count down from it, below the last count up, and between two
 * existing ones they interpolate when there is a gap. With no gap (or no existing
 * chapter at all) the list is renumbered 0..n-1 as before.
 */
internal fun stableSourceOrders(existing: List<Long?>): List<Long> {
    val matched = existing.withIndex().filter { it.value != null }
    if (matched.isEmpty()) return existing.indices.map { it.toLong() }
    val result = LongArray(existing.size)
    val first = matched.first()
    for (i in 0 until first.index) result[i] = first.value!! - (first.index - i)
    val last = matched.last()
    for (i in last.index + 1 until existing.size) result[i] = last.value!! + (i - last.index)
    for ((a, b) in matched.zipWithNext()) {
        result[a.index] = a.value!!
        val gap = b.index - a.index - 1
        if (gap == 0) continue
        if (b.value!! - a.value!! <= gap) return existing.indices.map { it.toLong() }
        for (i in 1..gap) result[a.index + i] = a.value!! + i
    }
    result[last.index] = last.value!!
    return result.toList()
}
