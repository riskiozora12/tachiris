package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.log.xLogE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import kotlin.time.Duration.Companion.seconds

/**
 * This class is used to manage chapter downloads in the application. It must be instantiated once
 * and retrieved through dependency injection. You can use this class to queue new chapters or query
 * downloaded chapters.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadManager(
    private val context: Context,
    private val provider: DownloadProvider,
    private val cache: DownloadCache,
    private val getCategories: GetCategories,
    private val getManga: GetManga,
    private val getChapter: GetChapter,
    private val sourceManager: SourceManager,
    private val downloadPreferences: DownloadPreferences,
    private val downloader: Downloader,
    private val pendingDeleter: DownloadPendingDeleter,
    @AppCoroutineScope private val scope: CoroutineScope,
) {

    val queueState
        get() = downloader.queueState

    val isDownloaderRunning
        get() = DownloadWorker.isRunningFlow(context)

    /**
     * Starts the download worker, which runs the downloader.
     */
    fun startDownloads(force: Boolean = false) {
        // P22-DL-01: automatic starts do not lift a manual pause.
        if (downloader.isPaused && !force) return
        // P22-DL-03: even if the downloader is already running (e.g. an
        // editQueue restart detached it from its worker), enqueue the
        // worker so the FGS is (re)attached; the worker attaches to a
        // running downloader instead of failing.
        DownloadWorker.start(context, force)
    }

    /**
     * Tells the downloader to pause downloads.
     */
    suspend fun pauseDownloads() {
        downloader.pause()
    }

    /**
     * Empties the download queue.
     */
    suspend fun clearQueue() {
        downloader.clearQueue()
        downloader.stop()
    }

    /**
     * Returns the download from queue if the chapter is queued for download
     * else it will return null which means that the chapter is not queued for download
     *
     * @param chapterId the chapter to check.
     */
    fun getQueuedDownloadOrNull(chapterId: Long): Download? {
        return queueState.value.find { it.chapter.id == chapterId }
    }

    /**
     * Returns the queued downloads by chapter id, for looking up many chapters at once.
     */
    fun getQueuedDownloadsByChapterId(): Map<Long, Download> {
        return queueState.value.associateBy { it.chapter.id }
    }

    suspend fun startDownloadNow(chapterId: Long) {
        // If not in queue try to start a new download
        val toAdd = getQueuedDownloadOrNull(chapterId) ?: downloadFromChapterId(chapterId) ?: return
        downloader.updateQueue(
            { queue ->
                val (existing, others) = queue.partition { it.chapter.id == chapterId }
                listOf(existing.firstOrNull() ?: toAdd) + others
            },
            reviveChapterIds = setOf(chapterId),
        )
        startDownloads()
    }

    private suspend fun downloadFromChapterId(chapterId: Long): Download? {
        val chapter = getChapter.await(chapterId) ?: return null
        val manga = getManga.await(chapter.mangaId) ?: return null
        val source = sourceManager.get(manga.source) as? HttpSource ?: return null

        return Download(source, manga, chapter)
    }

    /**
     * Reorders the download queue.
     *
     * @param downloads the queue in its new order. Downloads that left the queue since are dropped, and ones
     * that joined it are kept at the end.
     */
    suspend fun reorderQueue(downloads: List<Download>) {
        downloader.updateQueue(transform = { queue ->
            val queueById = queue.associateBy { it.chapter.id }
            val orderedIds = downloads.mapTo(HashSet()) { it.chapter.id }
            downloads.mapNotNull { queueById[it.chapter.id] } + queue.filter { it.chapter.id !in orderedIds }
        })
    }

    /**
     * Tells the downloader to enqueue the given list of chapters.
     *
     * @param manga the manga of the chapters.
     * @param chapters the list of chapters to enqueue.
     * @param autoStart whether to start the downloader after enqueing the chapters.
     */
    suspend fun downloadChapters(manga: Manga, chapters: List<Chapter>, autoStart: Boolean = true) {
        if (downloader.queueChapters(manga, chapters, autoStart)) {
            startDownloads()
        }
    }

    /**
     * Tells the downloader to enqueue the given list of downloads at the start of the queue.
     *
     * @param downloads the list of downloads to enqueue.
     */
    suspend fun addDownloadsToStartOfQueue(downloads: List<Download>) {
        if (downloads.isEmpty()) return
        downloader.updateQueue(
            { queue ->
                val chapterIds = downloads.mapTo(HashSet()) { it.chapter.id }
                downloads + queue.filter { it.chapter.id !in chapterIds }
            },
            reviveChapterIds = downloads.mapTo(HashSet()) { it.chapter.id },
        )
        startDownloads()
    }

    /**
     * Returns the page images of a downloaded chapter, in reading order.
     *
     * @param source the source of the chapter.
     * @param manga the manga of the chapter.
     * @param chapter the downloaded chapter.
     */
    suspend fun getPageFiles(source: Source, manga: Manga, chapter: Chapter): List<UniFile> {
        val chapterDir = provider.findChapterDir(
            chapter.name,
            chapter.scanlator,
            chapter.url,
            /* SY --> */ manga.ogTitle /* SY <-- */,
            source,
            manga.url,
        )
        val files = withContext(Dispatchers.IO) {
            chapterDir?.listFiles().orEmpty()
                .filter { it.isFile && it.name?.lowercase()?.endsWith(".cbi") != true && ImageUtil.isImage(it.name) { it.openInputStream() } } // P26-807
        }

        if (files.isEmpty()) {
            throw Exception(context.stringResource(MR.strings.page_list_empty_error))
        }

        // SY -->
        return files.sortedWith(
            compareBy<UniFile> { DownloadValidation.pageNumberOf(it.name.orEmpty()) ?: Int.MAX_VALUE }
                .thenBy { it.name },
        )
        // SY <--
    }

    /**
     * Returns the ids of the downloaded chapters among the given chapters of the manga.
     *
     * @param chapters the chapters to query, all of [manga].
     * @param manga the manga of the chapters.
     */
    fun getDownloadedChapterIds(chapters: List<Chapter>, manga: Manga): Set<Long> {
        return cache.getDownloadedChapterIds(chapters, /* SY --> */ manga.ogTitle /* SY <-- */, manga.source, manga.url)
    }

    /**
     * Returns true if the chapter is downloaded.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param mangaTitle the title of the manga to query.
     * @param sourceId the id of the source of the chapter.
     */
    fun isChapterDownloaded(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        sourceId: Long,
        mangaUrl: String? = null,
    ): Boolean {
        return cache.isChapterDownloaded(chapterName, chapterScanlator, chapterUrl, mangaTitle, sourceId, mangaUrl)
    }

    /**
     * Returns true if the chapter is present on disk, bypassing the directory cache.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param mangaTitle the title of the manga to query.
     * @param source the source of the chapter.
     */
    suspend fun isChapterDownloadedOnDisk(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        source: Source,
        mangaUrl: String? = null,
    ): Boolean {
        // SY -->
        // An empty/partial folder is not a download; the reader must fall
        // back to the online loader instead of opening an empty chapter.
        val chapterDir = provider.findChapterDir(chapterName, chapterScanlator, chapterUrl, mangaTitle, source, mangaUrl)
            ?: return false
        return withContext(Dispatchers.IO) { provider.isValidDownloadedChapter(chapterDir) }
        // SY <--
    }

    /**
     * Returns the amount of downloaded chapters.
     */
    fun getDownloadCount(): Int {
        return cache.getTotalDownloadCount()
    }

    /** D18-6: emits when the download cache changes. */
    val downloadChanges get() = cache.changes

    /**
     * Returns the amount of downloaded chapters for a manga.
     *
     * @param manga the manga to check.
     */
    fun getDownloadCount(manga: Manga): Int {
        return cache.getDownloadCount(manga)
    }

    /**
     * Returns the amount of downloaded chapters for each of the given manga, keyed by manga id.
     *
     * @param manga the manga to check.
     */
    fun getDownloadCounts(manga: List<Manga>): Map<Long, Int> {
        return cache.getDownloadCounts(manga)
    }

    suspend fun cancelQueuedDownloads(downloads: List<Download>) {
        downloader.dequeue(downloads.map { it.chapter })
    }

    /**
     * Deletes the directories of a list of downloaded chapters.
     *
     * @param chapters the list of chapters to delete.
     * @param manga the manga of the chapters.
     * @param source the source of the chapters.
     */
    suspend fun deleteChapters(chapters: List<Chapter>, manga: Manga, source: Source) {
        withContext(Dispatchers.IO) {
            val filteredChapters = getChaptersToDelete(chapters, manga)
            if (filteredChapters.isEmpty()) {
                return@withContext
            }

            downloader.dequeue(filteredChapters)

            val (mangaDir, chapterDirs) = provider.findChapterDirs(filteredChapters, manga, source)
            chapterDirs.forEach { it.delete() }
            cache.removeChapters(filteredChapters, manga)

            // Delete manga directory if empty
            if (mangaDir?.listFiles()?.isEmpty() == true) {
                deleteManga(manga, source, removeQueued = false)
            }
        }
    }

    /**
     * Deletes the directory of a downloaded manga.
     *
     * @param manga the manga to delete.
     * @param source the source of the manga.
     * @param removeQueued whether to also remove queued downloads.
     */
    suspend fun deleteManga(manga: Manga, source: Source, removeQueued: Boolean = true) {
        withContext(Dispatchers.IO) {
            if (removeQueued) {
                downloader.removeFromQueue(manga)
            }
            provider.findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source, manga.url)?.delete()
            cache.removeManga(manga)

            // Delete source directory if empty
            val sourceDir = provider.findSourceDir(source)
            if (sourceDir?.listFiles()?.isEmpty() == true) {
                sourceDir.delete()
                cache.removeSource(source)
            }
        }
    }

    // SY -->

    /**
     * return the list of all manga folders
     */
    fun getSourceDirName(source: Source): String = provider.getSourceDirName(source)

    suspend fun getMangaFolders(source: Source): List<UniFile> {
        return provider.findSourceDir(source)?.listFiles()?.toList().orEmpty()
    }

    /** All folder names [mangaTitle] may have downloaded under; see DownloadProvider.getMangaDirNames. */
    fun getMangaDirNames(mangaTitle: String): Set<String> = provider.getMangaDirNames(mangaTitle)

    /**
     * Deletes the directories of chapters that were read or have no match
     *
     * @param allChapters the list of chapters to delete.
     * @param manga the manga of the chapters.
     * @param source the source of the chapters.
     */
    suspend fun cleanupChapters(
        allChapters: List<Chapter>,
        manga: Manga,
        source: Source,
        removeRead: Boolean,
        removeNonFavorite: Boolean,
    ): Int {
        var cleaned = 0

        if (removeNonFavorite && !manga.favorite) {
            // P19-807: look up, never create, on cleanup paths.
            val mangaFolder = provider.findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source, manga.url)
            if (mangaFolder != null) {
                cleaned += 1 + mangaFolder.listFiles().orEmpty().size
                mangaFolder.delete()
                cache.removeManga(manga)
                return cleaned
            }
        }

        // With no chapters in the database every folder looks unmatched; that
        // is a missing basis for judging orphans, not proof they are orphans.
        if (allChapters.isEmpty()) {
            xLogE("Cleanup skipped, no chapters known for " + /* SY --> */ manga.ogTitle /* SY <-- */)
            return cleaned
        }

        val filesWithNoChapter = provider.findUnmatchedChapterDirs(allChapters, manga, source)
        cleaned += filesWithNoChapter.size
        cache.removeFolders(filesWithNoChapter.mapNotNull { it.name }, manga)
        filesWithNoChapter.forEach { it.delete() }

        if (removeRead) {
            val readChapters = allChapters.filter { it.read }
            val readChapterDirs = provider.findChapterDirs(readChapters, manga, source)
            readChapterDirs.second.forEach { it.delete() }
            cleaned += readChapterDirs.second.size
            cache.removeChapters(readChapters, manga)
        }

        if (cache.getDownloadCount(manga) == 0) {
            val mangaFolder = provider.findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source, manga.url) // P19-807
            // Only an empty folder may be removed here. A non-empty folder while the cache
            // reports zero downloads is a cache/disk mismatch: deleting it would destroy
            // chapter files the cache simply failed to count.
            if (mangaFolder != null && mangaFolder.listFiles().isNullOrEmpty()) {
                mangaFolder.delete()
                cache.removeManga(manga)
            } else {
                xLogE("Cache and download folder doesn't match for " + /* SY --> */ manga.ogTitle /* SY <-- */)
            }
        }
        return cleaned
    }
    // SY <--

    /**
     * Adds a list of chapters to be deleted later.
     *
     * @param chapters the list of chapters to delete.
     * @param manga the manga of the chapters.
     */
    suspend fun enqueueChaptersToDelete(chapters: List<Chapter>, manga: Manga) {
        pendingDeleter.addChapters(getChaptersToDelete(chapters, manga), manga)
    }

    /**
     * Triggers the execution of the deletion of pending chapters.
     */
    suspend fun deletePendingChapters() {
        val pendingChapters = pendingDeleter.getPendingChapters()
        for ((manga, chapters) in pendingChapters) {
            val source = sourceManager.get(manga.source) ?: continue
            deleteChapters(chapters, manga, source)
        }
    }

    /**
     * Renames source download folder
     *
     * @param oldSource the old source.
     * @param newSource the new source.
     */
    suspend fun renameSource(oldSource: Source, newSource: Source): Boolean = withContext(Dispatchers.IO) {
        val oldFolder = provider.findSourceDir(oldSource) ?: return@withContext true
        val newName = provider.getSourceDirName(newSource)

        if (oldFolder.name == newName) return@withContext true

        val capitalizationChanged = oldFolder.name.equals(newName, ignoreCase = true)
        if (capitalizationChanged) {
            val tempName = newName + Downloader.TMP_DIR_SUFFIX
            if (!oldFolder.renameTo(tempName)) {
                logcat(LogPriority.ERROR) { "Failed to rename source download folder: ${oldFolder.name}" }
                return@withContext false
            }
        }

        val renamed = oldFolder.renameTo(newName)
        if (!renamed) {
            logcat(LogPriority.ERROR) { "Failed to rename source download folder: ${oldFolder.name}" }
        } else {
            cache.invalidateCache()
        }
        renamed
    }

    /**
     * Renames manga download folder
     *
     * @param manga the manga
     * @param newTitle the new manga title.
     */
    suspend fun renameManga(manga: Manga, newTitle: String) = withContext(Dispatchers.IO) {
        val source = sourceManager.getOrStub(manga.source)
        val oldFolder = provider.findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source, manga.url) ?: return@withContext
        val newName = provider.getMangaDirName(newTitle, manga.url, manga.source)

        if (oldFolder.name == newName) return@withContext

        // just to be safe, don't allow downloads for this manga while renaming it;
        // remember them so a rename never silently drops the queue
        val queuedForManga = downloader.queueState.value.filter { it.manga.id == manga.id }
        downloader.removeFromQueue(manga)

        val capitalizationChanged = oldFolder.name.equals(newName, ignoreCase = true)
        if (capitalizationChanged) {
            val tempName = newName + Downloader.TMP_DIR_SUFFIX
            if (!oldFolder.renameTo(tempName)) {
                logcat(LogPriority.ERROR) { "Failed to rename manga download folder: ${oldFolder.name}" }
                if (queuedForManga.isNotEmpty()) {
                    downloader.updateQueue(transform = { queue -> queue + queuedForManga })
                }
                return@withContext
            }
        }

        if (oldFolder.renameTo(newName)) {
            cache.renameManga(manga, oldFolder, newTitle)
        } else {
            logcat(LogPriority.ERROR) { "Failed to rename manga download folder: ${oldFolder.name}" }
        }
        if (queuedForManga.isNotEmpty()) {
            downloader.updateQueue(transform = { queue ->
                val queuedIds = queue.mapTo(HashSet()) { it.chapter.id }
                queue + queuedForManga.filter { it.chapter.id !in queuedIds }
            })
        }
    }

    /**
     * Renames an already downloaded chapter
     *
     * @param source the source of the manga.
     * @param manga the manga of the chapter.
     * @param oldChapter the existing chapter with the old name.
     * @param newChapter the target chapter with the new name.
     */
    suspend fun renameChapter(source: Source, manga: Manga, oldChapter: Chapter, newChapter: Chapter) =
        withContext(Dispatchers.IO) {
            val oldNames = provider.getValidChapterDirNames(oldChapter.name, oldChapter.scanlator, oldChapter.url)
            // P19-807: rename only looks up; it must not create folders.
            val mangaDir = provider.findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source, manga.url)
                ?: run {
                    logcat(LogPriority.ERROR) {
                        "Manga download folder doesn't exist. Skipping renaming after source sync"
                    }
                    return@withContext
                }

            // Assume there's only 1 version of the chapter name formats present
            val oldDownload = oldNames.asSequence()
                .mapNotNull { mangaDir.findFile(it) }
                .firstOrNull() ?: return@withContext

            var newName = provider.getChapterDirName(newChapter.name, newChapter.scanlator, newChapter.url)
            if (oldDownload.isFile && oldDownload.extension == "cbz") {
                newName += ".cbz"
            }

            if (oldDownload.name == newName) return@withContext

            if (oldDownload.renameTo(newName)) {
                cache.removeChapter(oldChapter, manga)
                cache.addChapter(newName, mangaDir, manga)
            } else {
                logcat(LogPriority.ERROR) { "Could not rename downloaded chapter: ${oldNames.joinToString()}" }
            }
        }

    private suspend fun getChaptersToDelete(chapters: List<Chapter>, manga: Manga): List<Chapter> {
        // Retrieve the categories that are set to exclude from being deleted on read
        val categoriesToExclude = downloadPreferences.removeExcludeCategories.get().map(String::toLong)

        val categoriesForManga = getCategories.await(manga.id)
            .map { it.id }
            .ifEmpty { listOf(0) }
        val filteredCategoryManga = if (categoriesForManga.intersect(categoriesToExclude).isNotEmpty()) {
            chapters.filterNot { it.read }
        } else {
            chapters
        }

        return if (!downloadPreferences.removeBookmarkedChapters.get()) {
            filteredCategoryManga.filterNot { it.bookmark }
        } else {
            filteredCategoryManga
        }
    }

    // PERF-17-01: one shared fan-out for all collectors, not one per collector
    private val sharedStatusFlow: Flow<Download> = queueState
        .flatMapLatest { downloads ->
            downloads.map { download -> download.statusFlow.drop(1).map { download } }.merge()
        }
        .shareIn(scope, SharingStarted.WhileSubscribed(5_000))

    private val sharedProgressFlow: Flow<Download> = queueState
        .flatMapLatest { downloads ->
            downloads.map { download -> download.progressFlow.drop(1).map { download } }.merge()
        }
        .shareIn(scope, SharingStarted.WhileSubscribed(5_000))

    fun statusFlow(): Flow<Download> = sharedStatusFlow.onStart {
        emitAll(queueState.value.filter { it.status == Download.State.DOWNLOADING }.asFlow())
    }

    fun progressFlow(): Flow<Download> = sharedProgressFlow.onStart {
        emitAll(queueState.value.filter { it.status == Download.State.DOWNLOADING }.asFlow())
    }
}
