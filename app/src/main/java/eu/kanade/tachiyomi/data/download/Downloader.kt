package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.model.getComicInfo
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.library.LibraryUpdateNotifier
import eu.kanade.tachiyomi.data.notification.NotificationHandler
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.storage.CbzCrypto
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.DiskUtil.NOMEDIA_FILE
import eu.kanade.tachiyomi.util.storage.saveTo
import exh.source.isEhBasedSource
import exh.util.DataSaver
import exh.util.DataSaver.Companion.withImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import logcat.LogPriority
import mihon.core.archive.ZipWriter
import mihon.core.archive.archiveReader
import mihon.core.metro.AppCoroutineScope
import mihon.data.cache.ChapterCache
import nl.adaptivity.xmlutil.serialization.XML
import okhttp3.Response
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.MR
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * This class is the one in charge of downloading chapters.
 *
 * Its queue contains the list of chapters to download.
 */
@Inject
@SingleIn(AppScope::class)
class Downloader(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val context: Context,
    private val provider: DownloadProvider,
    private val cache: DownloadCache,
    private val sourceManager: SourceManager,
    private val chapterCache: ChapterCache,
    private val downloadPreferences: DownloadPreferences,
    private val xml: XML,
    private val getCategories: GetCategories,
    private val getTracks: GetTracks,
    private val store: DownloadStore,
    private val notifier: DownloadNotifier,
    // SY -->
    private val sourcePreferences: SourcePreferences,
    private val cbzCrypto: CbzCrypto,
    private val chapterRepository: ChapterRepository,
    // SY <--
) {
    /**
     * Queue where active downloads are kept.
     */
    private val _queueState = MutableStateFlow<List<Download>>(emptyList())
    val queueState = _queueState.asStateFlow()

    // Held by every start, stop and queue edit, which come from the main thread, the download worker and the
    // deletion jobs, so a check of isRunning can't interleave with another caller's start or stop
    private val lock = Mutex()

    // Kept when canceled, so the next job can wait for it to finish
    @Volatile
    private var downloaderJob: Job? = null

    /**
     * Whether the downloader is running.
     */
    val isRunning: Boolean
        get() = downloaderJob?.isActive ?: false

    /**
     * Whether the downloader is paused
     */
    @Volatile
    var isPaused: Boolean = false

    // One storage failure pauses the whole queue; the rest of the run must
    // not each notify and re-pause (UND-02).
    private val storagePauseGate = StoragePauseGate()

    @Volatile
    private var queueClearedBeforeRestore = false

    @Volatile
    private var restoreFinished = false

    init {
        scope.launch(Dispatchers.Main, CoroutineStart.UNDISPATCHED) {
            val restored = withContext(Dispatchers.IO) { store.restore() }
            lock.withLock {
                restoreFinished = true
                if (!queueClearedBeforeRestore && restored.isNotEmpty()) {
                    val existingIds = _queueState.value.mapTo(HashSet()) { it.chapter.id }
                    val toAdd = restored.filter { it.chapter.id !in existingIds }
                    // Restored downloads are older than anything queued meanwhile.
                    _queueState.update { toAdd + it }
                    store.replaceAll(_queueState.value)
                }
            }
        }
    }

    /**
     * Starts the downloader. It doesn't do anything if it's already running or there isn't anything
     * to download.
     *
     * @return true if the downloader is started, false otherwise.
     *
     *
     * P22-DL-01: a manual pause is only lifted by an explicit resume
     * ([force] = FAB / notification resume / start-now). Automatic callers
     * (leaving the reader, library update finishing, auto-download) must not
     * resurrect a paused queue.
     */
    suspend fun start(force: Boolean = false): Boolean = lock.withLock {
        if (isPaused && !force) {
            false
        } else {
            startLocked()
        }
    }

    /** UND-17-02: start and return the owning job token, or null if already running/empty. */
    suspend fun startWithToken(): Job? = lock.withLock {
        if (startLocked()) downloaderJob else null
    }

    /** Stop only if [token] still owns the current run. */
    suspend fun stopIfOwner(token: Job?, reason: String? = null) = lock.withLock {
        if (token != null && downloaderJob === token) stopLocked(reason)
    }

    /**
     * Stops the downloader.
     */
    suspend fun stop(reason: String? = null) = lock.withLock { stopLocked(reason) }

    // Download jobs check these under the lock: by the time they get it, chapters may have been queued or the
    // downloader stopped and started again, and that newer run must not be stopped
    private suspend fun stopIfFinished(owner: Job) = lock.withLock {
        if (downloaderJob === owner && owner.isActive && areAllDownloadsFinished()) stopLocked()
    }

    /**
     * Pauses and stops the downloader, keeping the queue for a later start
     */
    suspend fun pause() = lock.withLock {
        pauseLocked()
        stopLocked()
    }

    /**
     * Removes everything from the queue.
     */
    suspend fun clearQueue() = lock.withLock {
        if (!restoreFinished) queueClearedBeforeRestore = true
        cancelDownloaderJob()

        internalClearQueue()
        notifier.dismissProgress()
    }

    private fun startLocked(): Boolean {
        if (isRunning || queueState.value.isEmpty()) {
            return false
        }

        val pending = queueState.value.filter { it.status != Download.State.DOWNLOADED }
        // SY -->
        // A job launched with nothing pending never finishes: its queue
        // collector suspends forever and isRunning stays true, blocking
        // every later start.
        if (pending.isEmpty()) return false
        // SY <--
        pending.forEach { if (it.status != Download.State.QUEUE) it.status = Download.State.QUEUE }

        isPaused = false
        storagePauseGate.reset()

        launchDownloaderJob()

        return true
    }

    private fun stopLocked(reason: String? = null) {
        cancelDownloaderJob()
        queueState.value
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach { it.status = Download.State.ERROR }

        // D26-703: a notification failure must not block download control.
        if (reason != null) {
            // P19-804: do not leak isPaused into the next stop.
            isPaused = false
            notifier.onWarning(reason)
            return
        }

        if (isPaused && queueState.value.isNotEmpty()) {
            runCatching { notifier.onPaused() }
        } else {
            runCatching { notifier.onComplete() }
        }

        isPaused = false
    }

    private fun pauseLocked() {
        cancelDownloaderJob()
        queueState.value
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach { it.status = Download.State.QUEUE }
        isPaused = true
    }

    /**
     * Prepares the subscriptions to start downloading.
     */
    private fun launchDownloaderJob() {
        if (isRunning) return

        val previousJob = downloaderJob
        downloaderJob = scope.launch {
            // Page writes block, so a canceled job can still be writing the pages this one would start on. Not
            // cancelable, so a job canceled while waiting still finishes after the one before it.
            withContext(NonCancellable) { previousJob?.join() }
            val owner = coroutineContext.job

            val activeDownloadsFlow = combine(
                queueState,
                downloadPreferences.parallelSourceLimit.changes(),
            ) { a, b -> a to b }.transformLatest { (queue, parallelCount) ->
                while (true) {
                    val activeDownloads = queue.asSequence()
                        // Ignore completed downloads, leave them in the queue
                        .filter { it.status.value <= Download.State.DOWNLOADING.value }
                        .groupBy { it.source }
                        .toList()
                        .take(parallelCount.coerceIn(1, 10)) // P19-806: restored prefs can be out of range
                        .map { (_, downloads) -> downloads.first() }
                    emit(activeDownloads)

                    if (activeDownloads.isEmpty()) break
                    // Suspend until a download enters the ERROR state
                    val activeDownloadsErroredFlow =
                        combine(activeDownloads.map(Download::statusFlow)) { states ->
                            states.contains(Download.State.ERROR)
                        }.filter { it }
                    activeDownloadsErroredFlow.first()
                }
            }
                .distinctUntilChanged()

            // Use supervisorScope to cancel child jobs when the downloader job is cancelled
            supervisorScope {
                val sourceJobs = mutableMapOf<HttpSource, Job>()
                // Keyed by chapter id: Download is a data class with var chapter,
                // so mutating chapter after insert changes its hashCode and every
                // lookup (contains/remove/cancel) misses (BUG-DL-001).
                val downloadJobs = ConcurrentHashMap<Long, Job>()

                // A source runs several of its chapters at once, so a removed one is stopped by itself
                // SY -->
                val queueCollector = launch {
                    queueState.collect { queue ->
                        val queuedIds = queue.mapTo(HashSet()) { it.chapter.id }
                        downloadJobs.keys.filter { it !in queuedIds }.forEach { downloadJobs.remove(it)?.cancel() }
                        // Queue emptied or finished from outside (removeFromQueue,
                        // clearQueue): nothing will call stopIfFinished, so do it
                        // here instead of running forever with no work.
                        if (downloadJobs.isEmpty() && (queue.isEmpty() || areAllDownloadsFinished())) {
                            scope.launch { stopIfFinished(owner) }
                        }
                    }
                }
                // SY <--

                try {
                    activeDownloadsFlow.collectLatest { activeDownloads ->
                        val activeSources = activeDownloads.map { it.source }
                        val sourceJobsToStop = sourceJobs.filter { it.key !in activeSources }
                        sourceJobsToStop.forEach { (source, job) ->
                            job.cancel()
                            sourceJobs.remove(source)
                        }

                        val sourcesToStart = activeSources.filter { it !in sourceJobs }
                        sourcesToStart.forEach { source ->
                            sourceJobs[source] = launchSourceJob(source, downloadJobs, owner)
                        }
                    }
                    // SY -->
                } finally {
                    // The collector above never completes on its own; without
                    // cancelling it the supervisor (and isRunning) never ends.
                    queueCollector.cancel()
                }
                // SY <--
            }
        }
    }

    /**
     * Downloads the queued chapters of [source] in queue order. They share the source's page slots, and the next
     * chapter starts once every page of the current one has a slot, so slots don't sit idle while a chapter's last
     * pages finish and it's archived.
     */
    private fun CoroutineScope.launchSourceJob(
        source: HttpSource,
        downloadJobs: MutableMap<Long, Job>,
        owner: Job,
    ) = launch(Dispatchers.IO) {
        val slots = Semaphore(downloadPreferences.parallelPageLimit.get().coerceIn(1, 15)) // P19-806
        while (true) {
            // A canceled job can mark a chapter as downloading after it's been reset, so that counts as waiting too
            val download = queueState
                .map { queue ->
                    queue.firstOrNull {
                        it.source == source &&
                            (it.status == Download.State.QUEUE || it.status == Download.State.DOWNLOADING) &&
                            it.chapter.id !in downloadJobs
                    }
                }
                .filterNotNull()
                .first()
            val pagesStarted = CompletableDeferred<Unit>()
            val job = launchDownloadJob(download, slots, pagesStarted, owner)
            downloadJobs[download.chapter.id] = job
            job.invokeOnCompletion {
                downloadJobs.remove(download.chapter.id, job)
                // A job canceled before it starts never reaches its finally block
                pagesStarted.complete(Unit)
            }
            pagesStarted.await()
        }
    }

    private fun CoroutineScope.launchDownloadJob(
        download: Download,
        slots: Semaphore,
        pagesStarted: CompletableDeferred<Unit>,
        owner: Job,
    ) = launch(Dispatchers.IO) {
        try {
            // Removed from the queue between being picked and starting
            if (download !in queueState.value) return@launch

            downloadChapter(download, slots, pagesStarted)

            // Remove successful download from queue
            if (download.status == Download.State.DOWNLOADED) {
                removeFromQueue(download)
            }
            stopIfFinished(owner)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            // A poison chapter errors alone; stopping the whole downloader
            // left it QUEUE at the head, so resume repeated the failure.
            logcat(LogPriority.ERROR, e)
            download.status = Download.State.ERROR
            notifier.onError(e.message, download.chapter.name, download.manga.title, download.manga.id)
            stopIfFinished(owner)
        } finally {
            // Also when the chapter fails before its pages, so the source moves on to the next one
            pagesStarted.complete(Unit)
        }
    }

    /**
     * Destroys the downloader subscriptions.
     */
    private fun cancelDownloaderJob() {
        downloaderJob?.cancel()
    }

    @Volatile
    private var lastQueueWarningAt = 0L

    /**
     * Creates a download object for every chapter and adds them to the downloads queue.
     *
     * @param manga the manga of the chapters to download.
     * @param chapters the list of chapters to download.
     * @param autoStart whether to start the downloader after enqueing the chapters.
     * @return true if the downloader should be started.
     */
    suspend fun queueChapters(manga: Manga, chapters: List<Chapter>, autoStart: Boolean): Boolean {
        if (chapters.isEmpty()) return false

        val source = sourceManager.get(manga.source) as? HttpSource ?: return false
        val wasEmpty = queueState.value.isEmpty()
        val chaptersToQueue = withContext(Dispatchers.IO) {
            val downloadedChapterIds = provider.findDownloadedChapterIds(chapters, manga, source)
            val queuedChapterIds = queueState.value.mapTo(HashSet()) { it.chapter.id }
            chapters
                // Filter out those already downloaded.
                .filter { it.id !in downloadedChapterIds }
                .asSequence()
                // Add chapters to queue from the start.
                .sortedByDescending { it.sourceOrder }
                // Filter out those already enqueued.
                .filter { it.id !in queuedChapterIds }
                // Create a download for each one.
                .map { Download(source, manga, it) }
                .toList()
        }

        if (chaptersToQueue.isNotEmpty()) {
            val queuedBefore = queueState.value.count { it.source !is UnmeteredSource }
            val maxFromSourceBefore = queueState.value
                .groupBy { it.source }
                .filterKeys { it !is UnmeteredSource }
                .maxOfOrNull { it.value.size }
                ?: 0
            addAllToQueue(chaptersToQueue)

            // P22-NTF-05: warn on the queue size AFTER adding, not only when
            // the queue was empty and auto-starting. Adding 100 chapters to a
            // queue of 1, or auto-download after a library update, used to
            // skip the anti-ban warning entirely. Throttled so small adds to
            // an already-large queue do not spam it.
            val queuedDownloads = queueState.value.count { it.source !is UnmeteredSource }
            val maxDownloadsFromSource = queueState.value
                .groupBy { it.source }
                .filterKeys { it !is UnmeteredSource }
                .maxOfOrNull { it.value.size }
                ?: 0
            val crossedThreshold =
                (
                    queuedBefore <= DOWNLOADS_QUEUED_WARNING_THRESHOLD &&
                        queuedDownloads > DOWNLOADS_QUEUED_WARNING_THRESHOLD
                    ) ||
                    (
                        maxFromSourceBefore <= CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD &&
                            maxDownloadsFromSource > CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD
                        ) ||
                    chaptersToQueue.size > CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD
            val now = System.currentTimeMillis()
            if (crossedThreshold && now - lastQueueWarningAt > QUEUE_WARNING_THROTTLE_MS) {
                lastQueueWarningAt = now
                notifier.onWarning(
                    context.stringResource(
                        MR.strings.download_queue_size_warning,
                        context.stringResource(MR.strings.app_name),
                    ),
                    WARNING_NOTIF_TIMEOUT_MS,
                    NotificationHandler.openUrl(context, LibraryUpdateNotifier.HELP_WARNING_URL),
                )
            }

            // Start downloader if needed
            if (autoStart && wasEmpty) {
                return true
            }
        }
        return false
    }

    /**
     * Returns the chapter's tmp directory, or null when the chapter is
     * already downloaded, already errored, or the queue paused for storage.
     * Throws on SAF failures so the caller can error just this chapter.
     */
    private suspend fun setupChapterDir(
        download: Download,
        mangaDir: UniFile,
        chapterDirname: String,
    ): Pair<UniFile, List<UniFile>>? {
        // Being stopped after the download is moved into place but before it's indexed leaves a finished download
        // on disk that is still queued, and downloading it again would save a second copy next to it
        // SY -->
        // Mere existence is not a finished download. A chapter with a manifest
        // is trusted only when every page matches it; a legacy chapter without
        // one is trusted only when its page run matches the source page count
        // (checked by the caller). A partial/corrupt leftover is kept until a
        // complete download replaces it, so a failed retry does not destroy
        // what was there.
        val existingDownloads = listOfNotNull(
            mangaDir.findFile("$chapterDirname.cbz"),
            mangaDir.findFile(chapterDirname),
        ).filter { existing ->
            val empty = (existing.isFile && existing.length() == 0L) ||
                (existing.isDirectory && existing.listFiles().isNullOrEmpty())
            if (empty) existing.delete()
            !empty
        }
        if (existingDownloads.any { provider.isValidDownloadedChapter(it, requireManifest = true) }) {
            mangaDir.findFile(chapterDirname + TMP_DIR_SUFFIX)?.delete()
            cache.addChapter(chapterDirname, mangaDir, download.manga)
            download.status = Download.State.DOWNLOADED
            return null
        }
        // SY <--

        // Checked after the already-downloaded case, which needs no space.
        // A full disk fails every queued chapter identically, so pause the
        // queue with this chapter still QUEUE for a later resume.
        val availSpace = DiskUtil.getAvailableStorageSpace(context, mangaDir)
        if (availSpace != -1L && availSpace < MIN_DISK_SPACE) {
            pauseForStorageFailure(
                download,
                context.stringResource(MR.strings.download_insufficient_space),
            )
            return null
        }

        val tmpDir = mangaDir.createDirectory(chapterDirname + TMP_DIR_SUFFIX)
            ?: throw IllegalStateException("Failed to create download directory: $chapterDirname$TMP_DIR_SUFFIX")
        return tmpDir to existingDownloads
    }

    /**
     * Pauses the whole queue once per run for a storage failure that would
     * fail every chapter, leaving [download] QUEUE so resume retries it.
     */
    private suspend fun pauseForStorageFailure(download: Download, message: String?) {
        if (!storagePauseGate.tryAcquire()) return
        logcat(LogPriority.ERROR) { "Pausing downloads for a storage failure: $message" }
        notifier.onError(message, download.chapter.name, download.manga.title, download.manga.id)
        // Pausing cancels this download's own job; it must still finish
        // taking the lock and stopping, or the queue would spin on QUEUE.
        withContext(NonCancellable) { pause() }
    }

    /**
     * Downloads a chapter.
     *
     * @param download the chapter to be downloaded.
     * @param slots the page download slots of the chapter's source.
     * @param pagesStarted completed once every page has a slot.
     */
    private suspend fun downloadChapter(download: Download, slots: Semaphore, pagesStarted: CompletableDeferred<Unit>) {
        // UND-17-05: chapter may have been renamed while queued
        runCatching { chapterRepository.getChapterById(download.chapter.id) }
            .getOrNull()?.let { download.chapter = it }
        val mangaDir =
            provider.getMangaDir(/* SY --> */ download.manga.ogTitle /* SY <-- */, download.source, download.manga.url).getOrElse { e ->
                // No download directory (SAF revoked, storage gone) fails every
                // chapter the same way: pause with this one still QUEUE instead
                // of draining the queue into ERRORs.
                pauseForStorageFailure(download, e.message)
                return
            }

        // No disk check here: setupChapterDir pauses the whole queue once
        // instead of draining it into per-chapter ERRORs (BUG-DL-002).

        var chapterDirname = provider.getChapterDirName(
            download.chapter.name,
            download.chapter.scanlator,
            download.chapter.url,
        )

        // Setup failures (SAF findFile/listFiles/createDirectory) belong to
        // this chapter: outside a try they stopped every download and left
        // this chapter QUEUE at the head of its source.
        val (tmpDir, existingDownloads) = try {
            setupChapterDir(download, mangaDir, chapterDirname)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
            download.status = Download.State.ERROR
            notifier.onError(e.message, download.chapter.name, download.manga.title, download.manga.id)
            return
        } ?: return

        try {
            // UND-17-03: a retry after failure must not reuse signed URLs forever;
            // refetch the page list when any page errored last attempt.
            if (download.pages?.any { it.status is Page.State.Error } == true) {
                download.pages = null
            }
            // If the page list already exists, start from the file
            val pageList = download.pages ?: run {
                // Otherwise, pull page list from network and add them to download object
                // SY -->
                // A source that never answers must not hold the chapter (and
                // its page slots) in DOWNLOADING forever.
                val pages = withTimeout(PAGE_LIST_TIMEOUT) {
                    download.source.getPageList(download.chapter.toSChapter())
                }
                // SY <--

                if (pages.isEmpty()) {
                    throw Exception(context.stringResource(MR.strings.page_list_empty_error))
                }
                // Don't trust index from source
                val reIndexedPages = pages.mapIndexed { index, page ->
                    Page(index, page.url, page.imageUrl, page.musicKey)
                }
                download.pages = reIndexedPages
                reIndexedPages
            }

            // SY -->
            if (existingDownloads.any {
                    provider.isValidDownloadedChapter(it, expectedCount = pageList.size)
                }
            ) {
                tmpDir.delete()
                cache.addChapter(chapterDirname, mangaDir, download.manga)
                download.status = Download.State.DOWNLOADED
                return
            }
            // SY <--

            // SY -->
            val dataSaver = if (sourcePreferences.dataSaverDownloader.get()) {
                DataSaver(download.source, sourcePreferences)
            } else {
                DataSaver.NoOp
            }
            // SY <--

            // SY -->
            cleanupStaleTmpPages(tmpDir, pageList.size)
            // SY <--

            download.status = Download.State.DOWNLOADING

            // Start downloading images, consider we can have downloaded images already
            coroutineScope {
                pageList.forEachIndexed { index, page ->
                    slots.acquire()
                    // Released on completion, since a page canceled before it starts never runs its body
                    launch(Dispatchers.IO) {
                        // Fetch image URL if necessary
                        if (page.imageUrl.isNullOrEmpty()) {
                            page.status = Page.State.LoadPage
                            try {
                                page.imageUrl = download.source.getImageUrl(page)
                            } catch (e: Throwable) {
                                if (e is CancellationException) throw e
                                page.status = Page.State.Error(e)
                                notifier.onError(e.message, download.chapter.name, download.manga.title, download.manga.id)
                                notifier.onProgressChange(download)
                                return@launch
                            }
                        }

                        getOrDownloadImage(page, index + 1, download, tmpDir, /* SY --> */ dataSaver /* SY <-- */)
                        notifier.onProgressChange(download)
                    }.invokeOnCompletion { slots.release() }
                }
                pagesStarted.complete(Unit)
            }

            // Do after download completes

            if (!isDownloadSuccessful(download, tmpDir)) {
                download.status = Download.State.ERROR
                return
            }

            createComicInfoFile(
                tmpDir,
                download.manga,
                download.chapter,
                download.source,
            )

            // UND-17-05: renamed while downloading -> finalize under the new name
            runCatching { chapterRepository.getChapterById(download.chapter.id) }.getOrNull()?.let { fresh ->
                if (fresh.name != download.chapter.name || fresh.scanlator != download.chapter.scanlator) {
                    download.chapter = fresh
                    chapterDirname = provider.getChapterDirName(fresh.name, fresh.scanlator, fresh.url)
                }
            }
            // SY -->
            writeDownloadManifest(tmpDir)
            // The complete download replaces any partial/corrupt leftover only
            // now, so a failed attempt above left the old copy untouched.
            existingDownloads.forEach { it.delete() }
            // SY <--

            // Only rename the directory if it's downloaded
            if (downloadPreferences.saveChaptersAsCBZ.get()) {
                archiveChapter(mangaDir, chapterDirname, tmpDir)
            } else if (!tmpDir.renameTo(chapterDirname)) {
                // Keep the _tmp folder: it holds the complete pages for resume.
                throw Exception("Failed to rename downloaded chapter folder: $chapterDirname")
            }
            cache.addChapter(chapterDirname, mangaDir, download.manga)

            DiskUtil.createNoMediaFile(tmpDir, context)

            download.status = Download.State.DOWNLOADED
        } catch (error: Throwable) {
            if (error is CancellationException && error !is kotlinx.coroutines.TimeoutCancellationException) throw error
            // If the page list threw, it will resume here
            logcat(LogPriority.ERROR, error)
            download.status = Download.State.ERROR
            notifier.onError(error.message, download.chapter.name, download.manga.title, download.manga.id)
        }
    }

    /**
     * Gets the image from the filesystem if it exists or downloads it otherwise.
     *
     * @param page the page to download.
     * @param pageNumber the position of the page in the chapter, from 1.
     * @param download the download of the page.
     * @param tmpDir the temporary directory of the download.
     */
    private suspend fun getOrDownloadImage(
        page: Page,
        pageNumber: Int,
        download: Download,
        tmpDir: UniFile,
        /* SY --> */
        dataSaver: DataSaver, /* SY <-- */
    ) {
        val digitCount = (download.pages?.size ?: 0).toString().length.coerceAtLeast(3)
        val filename = "%0${digitCount}d".format(Locale.ENGLISH, pageNumber)

        // SY -->
        // The identity covers the exact representation: original and every
        // data-saver variant of the same page are different bytes, and a page
        // the source replaced or reordered is a different page.
        val effectiveUrl = dataSaver.compress(page.imageUrl!!)
        val identity = DownloadValidation.resumeIdentity(effectiveUrl)
        // SY <--

        // Try to find the image file
        val imageFile = tmpDir.listFiles()?.firstOrNull {
            isDownloadedPageImage(it.name ?: return@firstOrNull false, filename)
        }?.takeIf { file ->
            // A page left by a killed process can be truncated or an HTML
            // error body saved under an image name; only a complete image
            // counts as downloaded, anything else is fetched again.
            // SY -->
            val valid = isCompletePageFile(file) &&
                readPageIdentities(tmpDir)[pageNumber] == identity
            // SY <--
            if (!valid) file.delete()
            valid
        }

        try {
            // UND-17-04: a complete _tmp page counts even if imageUrl is now
            // null/empty; empty URL with no file is an error, not a network call.
            if (imageFile == null && page.imageUrl.isNullOrEmpty()) {
                page.progress = 0
                page.status = Page.State.Error(Exception("Empty image URL"))
                return
            }
            // If the image is already downloaded, do nothing. Otherwise download from network
            if (imageFile == null) {
                // SY -->
                // The reader cache is keyed by image URL only, so it cannot
                // prove which variant it holds; only reuse it when the
                // downloader wants the original bytes anyway.
                val cached = if (effectiveUrl == page.imageUrl) {
                    copyImageFromCache(page.imageUrl!!, tmpDir, filename)
                } else {
                    null
                }
                val _ = cached
                    ?: downloadImage(page, download.source, tmpDir, filename, /* SY --> */ dataSaver /* SY <-- */)
                recordPageIdentity(tmpDir, pageNumber, identity)
                // SY <--
            }

            // When the page is ready, set progress (just in case) and status
            page.progress = 100
            page.status = Page.State.Ready
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            // A cancelled image call fails its read with an IOException
            currentCoroutineContext().ensureActive()
            // Mark this page as error and allow to download the remaining
            page.progress = 0
            page.status = Page.State.Error(e)
            notifier.onError(e.message, download.chapter.name, download.manga.title, download.manga.id)
        }
    }

    /**
     * Downloads the image from network to a file in tmpDir.
     *
     * @param page the page to download.
     * @param source the source of the page.
     * @param tmpDir the temporary directory of the download.
     * @param filename the filename of the image.
     */
    private suspend fun downloadImage(
        page: Page,
        source: HttpSource,
        tmpDir: UniFile,
        filename: String,
        // SY -->
        dataSaver: DataSaver,
        // SY <--
    ): UniFile {
        page.status = Page.State.DownloadImage
        page.progress = 0
        return try {
            flow {
                // SY -->
                // A partial page may only be resumed for the exact representation
                // it was started from. Toggling data-saver, changing its quality,
                // or a refreshed image URL (EH retry) makes the stored prefix a
                // different image; appending to it would splice two bodies.
                val identity = DownloadValidation.resumeIdentity(dataSaver.compress(page.imageUrl!!))
                val metaFile = tmpDir.findFile("$filename.tmp.meta")
                val storedIdentity = metaFile?.openInputStream()?.use {
                    it.readBytes().decodeToString().trim()
                }
                val existingFile = tmpDir.findFile("$filename.tmp")
                var file: UniFile = if (existingFile != null &&
                    DownloadValidation.shouldResume(storedIdentity, identity, existingFile.length())
                ) {
                    existingFile
                } else {
                    existingFile?.delete()
                    tmpDir.createFile("$filename.tmp")!!
                }
                (metaFile ?: tmpDir.createFile("$filename.tmp.meta")!!)
                    .openOutputStream().use { it.write(identity.toByteArray()) }
                // SY <--

                try {
                    // SY -->
                    // One stalled attempt must not hold its page slot forever;
                    // the retry below resumes from the partial file.
                    // withImage falls back to the original when the data saver
                    // proxy fails, including a truncated body surfacing while
                    // saving (E-NEW-001); the fallback starts from an empty file
                    // and rewrites the resume identity to the original, so
                    // compressed and original bytes never mix.
                    withTimeout(PAGE_DOWNLOAD_TIMEOUT) {
                        source.withImage(page, file.length(), dataSaver) { response, isFallback ->
                            if (isFallback) {
                                file.delete()
                                file = tmpDir.createFile("$filename.tmp")!!
                                val originalIdentity =
                                    DownloadValidation.resumeIdentity(page.imageUrl!!)
                                (
                                    tmpDir.findFile("$filename.tmp.meta")
                                        ?: tmpDir.createFile("$filename.tmp.meta")!!
                                    )
                                    .openOutputStream()
                                    .use { it.write(originalIdentity.toByteArray()) }
                            }
                            val existingLength = file.length()
                            response.use {
                                var expectedTotal: Long? = null
                                if (it.code == 206) {
                                    // Appending is only valid when the range starts exactly
                                    // where the partial file ends; a mismatched range would
                                    // silently corrupt the page.
                                    val contentRange = it.header("Content-Range")
                                    val rangeStart = contentRange
                                        ?.substringAfter("bytes ", "")
                                        ?.substringBefore('-')
                                        ?.toLongOrNull()
                                    if (rangeStart != existingLength) {
                                        file.delete()
                                        throw Exception("Resume range mismatch for page $filename")
                                    }
                                    expectedTotal = contentRange
                                        ?.substringAfter('/', "")
                                        ?.toLongOrNull()
                                } else {
                                    // A content-encoded body decodes to a different size
                                    // than its Content-Length, so only plain bodies can
                                    // be checked against it.
                                    val encoding = it.header("Content-Encoding")
                                    expectedTotal = if (encoding.isNullOrBlank() || encoding == "identity") {
                                        it.body.contentLength().takeIf { length -> length > 0 }
                                    } else {
                                        null
                                    }
                                }
                                it.body.source().saveTo(
                                    // If the server supports partial downloads (HTTP 206),
                                    // append to the existing file.
                                    // Otherwise, start from scratch and overwrite the file.
                                    stream = file.openOutputStream(it.code == 206),
                                )
                                val extension = getImageExtension(it, file)
                                val complete = (expectedTotal == null || file.length() == expectedTotal) &&
                                    isCompletePageFile(file, "$filename.$extension")
                                if (!complete) {
                                    file.delete()
                                    throw Exception("Downloaded page is not a complete image: $filename")
                                }
                                if (!file.renameTo("$filename.$extension")) {
                                    throw Exception("Failed to rename downloaded page: $filename")
                                }
                                tmpDir.findFile("$filename.tmp.meta")?.delete()
                            }
                        }
                    }
                    // SY <--
                } catch (e: HttpException) {
                    if (e.code == 416) {
                        file.delete()
                    }
                    throw e
                }
                emit(file)
            }
                // SY -->
                // Bounded retry: permanent HTTP errors fail at once, a 429 waits
                // out its Retry-After (or fails fast on a long ban) instead of
                // hammering the host every 2/4/8 seconds.
                .retryWhen { cause, attempt ->
                    val retryDelay = downloadRetryDelaySeconds(cause, attempt.toInt())
                    if (retryDelay != null) {
                        delay(retryDelay.seconds)
                        // UND-17-03: refresh possibly-expired image URL on retry (was EH-only)
                        runCatching { page.imageUrl = source.getImageUrl(page) }
                        // SY <--
                        true
                    } else {
                        false
                    }
                }
                .first()
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            // Page timeout, not user cancellation: surface as a page error
            // instead of cancelling sibling pages.
            currentCoroutineContext().ensureActive()
            throw java.io.IOException("Page download timed out", e)
        }
    }

    /**
     * Copies the image from cache to file in tmpDir, or returns null when it isn't cached.
     *
     * @param imageUrl the url of the image.
     * @param tmpDir the temporary directory of the download.
     * @param filename the filename of the image.
     */
    private suspend fun copyImageFromCache(imageUrl: String, tmpDir: UniFile, filename: String): UniFile? {
        val tmpFile = chapterCache.openImage(imageUrl)?.use { input ->
            // Delete temp file if it exists
            tmpDir.findFile("$filename.tmp")?.delete()
            // SY -->
            tmpDir.findFile("$filename.tmp.meta")?.delete()
            // SY <--
            tmpDir.createFile("$filename.tmp")!!.also { tmpFile ->
                tmpFile.openOutputStream().use { output ->
                    input.copyTo(output)
                }
            }
        } ?: return null
        chapterCache.removeImage(imageUrl)
        val extension = tmpFile.openInputStream().use { ImageUtil.findImageType(it) }
            ?: run {
                tmpFile.delete()
                return null
            }
        // SY -->
        if (!isCompletePageFile(tmpFile, "$filename.${extension.extension}")) {
            tmpFile.delete()
            return null
        }
        // SY <--
        if (!tmpFile.renameTo("$filename.${extension.extension}")) {
            tmpFile.delete()
            return null
        }
        return tmpFile
    }

    /**
     * Returns the extension of the downloaded image from the network response, or if it's null,
     * analyze the file. If everything fails, assume it's a jpg.
     *
     * @param response the network response of the image.
     * @param file the file where the image is already downloaded.
     */
    private fun getImageExtension(response: Response, file: UniFile): String {
        // UND-17-10: trust file content over the Content-Type header
        ImageUtil.findImageType { file.openInputStream() }?.let { return it.extension }
        val mime = response.body.contentType()?.run { if (type == "image") "image/$subtype" else null }
        return ImageUtil.getExtensionFromMimeType(mime) { file.openInputStream() }
    }

    /**
     * Checks if the download was successful.
     *
     * @param download the download to check.
     * @param tmpDir the directory where the download is currently stored.
     */
    private fun isDownloadSuccessful(
        download: Download,
        tmpDir: UniFile,
    ): Boolean {
        // Page list hasn't been initialized
        val downloadPageCount = download.pages?.size ?: return false

        // Ensure that all pages have been downloaded
        if (download.downloadedImages != downloadPageCount) {
            return false
        }

        // P19-802: every expected page must be present; extra image files
        // (stale digit width, duplicate extension, foreign file) must not
        // lock a complete chapter in ERROR forever.
        val digitCount = downloadPageCount.toString().length.coerceAtLeast(3)
        val presentFiles = tmpDir.listFiles().orEmpty().filter {
            val fileName = it.name.orEmpty()
            when {
                fileName in listOf(COMIC_INFO_FILE, NOMEDIA_FILE) -> false
                // SY -->
                fileName == DownloadValidation.MANIFEST_FILE -> false
                fileName == DownloadValidation.PAGE_IDENTITY_FILE -> false
                fileName.endsWith(".tmp.meta") -> false
                // SY <--
                fileName.endsWith(".tmp") -> false
                it.length() == 0L -> false
                !ImageUtil.isImage(fileName) -> false
                // Only count the first split page and not the others
                fileName.contains("__") && !fileName.endsWith("__001.jpg") -> false
                // SY -->
                !isCompletePageFile(it) -> false
                // SY <--
                else -> true
            }
        }
        return (1..downloadPageCount).all { pageNumber ->
            val prefix = "%0${digitCount}d".format(java.util.Locale.ENGLISH, pageNumber)
            presentFiles.any { isDownloadedPageImage(it.name.orEmpty(), prefix) }
        }
    }

    /**
     * Checks if the file name matches a downloaded page image.
     *
     * @param fileName Name of the file to check
     * @param pagePrefix Expected page prefix (e.g., "001")
     */
    private fun isDownloadedPageImage(fileName: String, pagePrefix: String): Boolean =
        !fileName.endsWith(".tmp") && (
            fileName.startsWith("$pagePrefix.") ||
                fileName.startsWith("${pagePrefix}__001.")
            )

    // SY -->
    private fun isCompletePageFile(file: UniFile, nameForType: String = file.name.orEmpty()): Boolean {
        val size = file.length()
        if (size <= 0) return false
        val head = ByteArray(16)
        val tail = ByteArray(16)
        val headLength: Int
        val tailLength: Int
        try {
            file.openInputStream().use { input ->
                headLength = readFully(input, head)
                if (runCatching { ImageUtil.findImageType { file.openInputStream() } }.getOrNull() == null) {
                    return false
                }
                // Skip to the last bytes without loading the page into memory
                var remaining = size - headLength - tail.size
                if (remaining > 0) {
                    val skipped = input.skip(remaining)
                    remaining -= skipped
                    while (remaining > 0) {
                        val read = input.read(ByteArray(minOf(8192L, remaining).toInt()))
                        if (read < 0) break
                        remaining -= read
                    }
                }
                tailLength = readFully(input, tail)
            }
        } catch (e: Exception) {
            return false
        }
        if (headLength <= 0 || tailLength <= 0) return false
        return DownloadValidation.isCompleteImage(
            nameForType,
            head.copyOf(headLength),
            tail.copyOf(tailLength),
            size,
        )
    }

    private fun readFully(input: java.io.InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read < 0) break
            total += read
        }
        return total
    }

    private val pageIdentityLock = Any()

    private fun readPageIdentities(tmpDir: UniFile): Map<Int, String> {
        val file = tmpDir.findFile(DownloadValidation.PAGE_IDENTITY_FILE) ?: return emptyMap()
        return runCatching {
            file.openInputStream().use {
                DownloadValidation.parsePageIdentities(it.readBytes().decodeToString())
            }
        }.getOrDefault(emptyMap())
    }

    private fun recordPageIdentity(tmpDir: UniFile, pageNumber: Int, identity: String) {
        synchronized(pageIdentityLock) {
            val identities = readPageIdentities(tmpDir).toMutableMap()
            identities[pageNumber] = identity
            val maxPage = identities.keys.maxOrNull() ?: pageNumber
            val ordered = (1..maxPage).map { identities[it].orEmpty() }
            val file = tmpDir.findFile(DownloadValidation.PAGE_IDENTITY_FILE)
                ?: tmpDir.createFile(DownloadValidation.PAGE_IDENTITY_FILE)!!
            file.openOutputStream().use {
                it.write(DownloadValidation.encodePageIdentities(ordered).toByteArray())
            }
        }
    }

    /**
     * Removes leftovers that can never belong to the current page list: pages
     * beyond its size and names from a different digit width (999 -> 1000
     * pages renames every file). Without this the orphan files make the
     * success count mismatch forever.
     */
    private fun cleanupStaleTmpPages(tmpDir: UniFile, pageCount: Int) {
        val digitCount = pageCount.toString().length.coerceAtLeast(3)
        tmpDir.listFiles().orEmpty().forEach { file ->
            val name = file.name ?: return@forEach
            if (name == DownloadValidation.MANIFEST_FILE ||
                name == DownloadValidation.PAGE_IDENTITY_FILE ||
                name == COMIC_INFO_FILE ||
                name == NOMEDIA_FILE
            ) {
                return@forEach
            }
            val pageNumber = DownloadValidation.pageNumberOf(name.removeSuffix(".tmp").removeSuffix(".tmp.meta"))
                ?: return@forEach
            val expectedPrefix = "%0${digitCount}d".format(Locale.ENGLISH, pageNumber)
            val matchesNaming = name.startsWith("$expectedPrefix.") ||
                name.startsWith("${expectedPrefix}__") ||
                name == "$expectedPrefix.tmp" ||
                name == "$expectedPrefix.tmp.meta"
            if (pageNumber > pageCount || !matchesNaming) {
                file.delete()
            }
        }
        // Identities for pages that no longer exist are stale too
        synchronized(pageIdentityLock) {
            val identities = readPageIdentities(tmpDir).filterKeys { it <= pageCount }
            if (identities.isNotEmpty()) {
                val ordered = (1..pageCount).map { identities[it].orEmpty() }
                val file = tmpDir.findFile(DownloadValidation.PAGE_IDENTITY_FILE)
                    ?: tmpDir.createFile(DownloadValidation.PAGE_IDENTITY_FILE)!!
                file.openOutputStream().use {
                    it.write(DownloadValidation.encodePageIdentities(ordered).toByteArray())
                }
            }
        }
    }

    private fun writeDownloadManifest(tmpDir: UniFile) {
        val pages = tmpDir.listFiles().orEmpty()
            .filter { it.isFile && ImageUtil.isImage(it.name) }
            .map { DownloadValidation.PageFile(it.name!!, it.length()) }
        val manifest = tmpDir.findFile(DownloadValidation.MANIFEST_FILE)
            ?: tmpDir.createFile(DownloadValidation.MANIFEST_FILE)!!
        manifest.openOutputStream().use {
            it.write(DownloadValidation.encodeManifest(pages).toByteArray())
        }
        // Resume bookkeeping must not end up in the finished chapter
        tmpDir.findFile(DownloadValidation.PAGE_IDENTITY_FILE)?.delete()
        tmpDir.listFiles().orEmpty()
            .filter { it.name?.endsWith(".tmp.meta") == true }
            .forEach { it.delete() }
    }
    // SY <--

    /**
     * Archive the chapter pages as a CBZ.
     */
    private fun archiveChapter(
        mangaDir: UniFile,
        dirname: String,
        tmpDir: UniFile,
    ) {
        // SY -->
        // Fail closed (P10-204): protection on but no password on this
        // device (e.g. the preference synced without the private password)
        // must not silently produce a plain CBZ. Throwing keeps the pages
        // in tmpDir, so the download can finish once a password is set.
        val encryptInfo = when (
            downloadEncryptionDecision(
                protectDownloads = cbzCrypto.getPasswordProtectDlPref(),
                passwordSet = cbzCrypto.isPasswordSet(),
            )
        ) {
            DownloadEncryption.ENCRYPT -> {
                {
                    ZipWriter.EncryptInfo(
                        cbzCrypto.getPreferredEncryptionAlgo(),
                        cbzCrypto.getDecryptedPasswordCbz(),
                    )
                }
            }
            DownloadEncryption.PLAIN -> null
            DownloadEncryption.FAIL_CLOSED -> throw IllegalStateException(
                "Download password protection is on but no CBZ password is set on this device",
            )
        }
        // SY <--

        // SY -->
        // The pages in tmpDir are the only copy until the archive is proven
        // readable, so nothing below may delete them on a failure path.
        val pageFiles = tmpDir.listFiles()
            ?.takeIf { it.isNotEmpty() }
            ?: throw Exception("No downloaded pages to archive for $dirname")
        val expectedEntries = pageFiles.associate { file ->
            (file.name ?: throw Exception("Downloaded page without a name in $dirname")) to file.length()
        }
        // SY <--
        val zip = mangaDir.createFile("$dirname.cbz$TMP_DIR_SUFFIX")
            ?: throw Exception(context.stringResource(MR.strings.download_cbz_create_error))
        try {
            ZipWriter(context, zip, /* SY --> */ encryptInfo /* SY <-- */).use { writer ->
                /* SY --> */pageFiles/* SY <-- */.forEach { file ->
                    writer.write(file)
                }
            }
            // SY -->
            // Reopen and check every entry before the pages are deleted: a
            // close/flush failure or a truncated write otherwise becomes a
            // DOWNLOADED chapter whose only copy is a broken archive.
            val actualEntries = zip.archiveReader(
                context,
                if (encryptInfo != null) cbzCrypto::getDecryptedPasswordCbz else null,
            ).use { it.entrySizes() }
            verifyCbzEntries(expectedEntries, actualEntries)
            // SY <--
        } catch (e: Exception) {
            // SY -->
            zip.delete()
            // SY <--
            throw e
        }
        if (!zip.renameTo("$dirname.cbz")) {
            // The pages in tmpDir are the only complete copy; deleting them
            // after a failed rename destroyed the finished download.
            zip.delete()
            throw Exception("Failed to rename chapter archive: $dirname.cbz")
        }
        tmpDir.delete()
    }

    /**
     * Creates a ComicInfo.xml file inside the given directory.
     */
    private suspend fun createComicInfoFile(
        dir: UniFile,
        manga: Manga,
        chapter: Chapter,
        source: HttpSource,
    ) {
        val categories = getCategories.await(manga.id).map { it.name.trim() }.takeUnless { it.isEmpty() }
        val urls = getTracks.await(manga.id)
            .mapNotNull { track ->
                track.remoteUrl.takeUnless { url -> url.isBlank() }?.trim()
            }
            .plus(source.getChapterUrl(chapter.toSChapter()).trim())
            .distinct()

        val comicInfo = getComicInfo(
            manga,
            chapter,
            urls,
            categories,
            source.name,
            // SY -->
            cbzCrypto.createComicInfoPadding(),
            // SY <--
        )

        // Remove the old file
        dir.findFile(COMIC_INFO_FILE)?.delete()
        dir.createFile(COMIC_INFO_FILE)!!.openOutputStream().use {
            val comicInfoString = xml.encodeToString(ComicInfo.serializer(), comicInfo)
            it.write(comicInfoString.toByteArray())
        }
    }

    /**
     * Returns true if all the queued downloads are in DOWNLOADED or ERROR state.
     */
    private fun areAllDownloadsFinished(): Boolean {
        return queueState.value.none { it.status.value <= Download.State.DOWNLOADING.value }
    }

    private fun addAllToQueue(downloads: List<Download>, persist: Boolean = true) {
        _queueState.update { queue ->
            // Callers filter off the queue's thread, so a chapter may have been queued in the meantime
            val queuedChapterIds = queue.mapTo(HashSet()) { it.chapter.id }
            val toAdd = downloads.filter { it.chapter.id !in queuedChapterIds }
            toAdd.forEach { download ->
                download.status = Download.State.QUEUE
            }
            if (persist) store.addAll(toAdd)
            queue + toAdd
        }
    }

    private fun removeFromQueue(download: Download) {
        _queueState.update {
            store.remove(download)
            if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                download.status = Download.State.NOT_DOWNLOADED
            }
            it - download
        }
        // UND-17-11: no stale paused/progress notification for an empty queue
        if (queueState.value.isEmpty()) notifier.dismissProgress()
    }

    private inline fun removeFromQueueIf(predicate: (Download) -> Boolean) {
        _queueState.update { queue ->
            val downloads = queue.filter { predicate(it) }
            store.removeAll(downloads)
            downloads.forEach { download ->
                if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            queue - downloads
        }
        if (queueState.value.isEmpty()) notifier.dismissProgress() // UND-17-11
    }

    private fun removeFromQueue(chapters: List<Chapter>) {
        val chapterIds = chapters.map { it.id }
        removeFromQueueIf { it.chapter.id in chapterIds }
    }

    suspend fun removeFromQueue(manga: Manga) = lock.withLock {
        removeFromQueueIf { it.manga.id == manga.id }
    }

    private fun internalClearQueue() {
        _queueState.update {
            it.forEach { download ->
                if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            store.clear()
            emptyList()
        }
    }

    /**
     * Replaces the queue with [transform] applied to the current queue. It runs under the lock, so downloads
     * queued or removed meanwhile aren't lost to a stale copy of the queue.
     */
    suspend fun updateQueue(
        transform: (List<Download>) -> List<Download>,
        reviveChapterIds: Set<Long> = emptySet(),
    ) = editQueue {
        // One update, since chapters are queued without the lock
        _queueState.update { queue ->
            val downloads = transform(queue).distinctBy { it.chapter.id }
            val kept = downloads.mapTo(HashSet()) { it.chapter.id }
            queue.forEach { download ->
                if (download.chapter.id !in kept &&
                    (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE)
                ) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            // In-flight chapters keep DOWNLOADING: demoting them made a
            // reorder look like a restart and could re-pick them.
            downloads.forEach {
                // Reordering must not revive failed/finished downloads; only
                // explicit start-now/add-to-start revives its own chapters.
                if (it.status != Download.State.DOWNLOADING &&
                    (
                        it.chapter.id in reviveChapterIds ||
                            (it.status != Download.State.ERROR && it.status != Download.State.DOWNLOADED)
                        )
                ) {
                    it.status = Download.State.QUEUE
                }
            }
            store.replaceAll(downloads)
            downloads
        }
    }

    /**
     * Removes [chapters] from the queue, keeping the state of the downloads that stay.
     */
    suspend fun dequeue(chapters: List<Chapter>) = editQueue {
        removeFromQueue(chapters)
    }

    private suspend inline fun editQueue(edit: () -> Unit) = lock.withLock {
        // No pause/restart of every source for one cancel or reorder: the
        // queue collector cancels removed downloads individually, source
        // jobs pick their next chapter in the new queue order, and the
        // active-source flow stops a source that fell out of the limit.
        val wasRunning = isRunning

        edit()

        if (wasRunning && queueState.value.isEmpty()) {
            stopLocked()
        }
    }

    companion object {
        private const val QUEUE_WARNING_THROTTLE_MS = 60_000L
        const val TMP_DIR_SUFFIX = "_tmp"
        const val WARNING_NOTIF_TIMEOUT_MS = 30_000L

        // SY -->
        private val PAGE_LIST_TIMEOUT = 90.seconds
        private val PAGE_DOWNLOAD_TIMEOUT = 10.minutes

        // SY <--
        const val CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD = 15
        private const val DOWNLOADS_QUEUED_WARNING_THRESHOLD = 30
    }
}

// Arbitrary minimum required space to start a download: 200 MB
private const val MIN_DISK_SPACE = 200L * 1024 * 1024

// SY -->

/**
 * Delay before retrying a failed page download, or null to give up.
 * Permanent HTTP errors (404/403/...) are never retried; a 429 waits out a
 * short Retry-After and fails fast on a long one so the queue does not keep
 * hitting a host that asked it to stop. Transient failures keep the old
 * 2/4/8 second backoff, three retries at most.
 */
internal fun downloadRetryDelaySeconds(cause: Throwable, attempt: Int): Long? {
    if (attempt >= 3) return null
    if (cause is CancellationException && cause !is kotlinx.coroutines.TimeoutCancellationException) return null
    val backoff = 2L shl attempt
    if (cause is HttpException) {
        return when {
            cause.code == 429 ->
                cause.retryAfterSeconds
                    ?.takeIf { it <= MAX_INLINE_RETRY_AFTER_SECONDS }
                    ?.coerceAtLeast(backoff)
                    ?: if (cause.retryAfterSeconds == null) backoff else null
            cause.code in 500..599 -> backoff
            else -> null
        }
    }
    return backoff
}

private const val MAX_INLINE_RETRY_AFTER_SECONDS = 60L
// SY <--

/**
 * Lets only the first storage failure of a download run pause the queue.
 */
internal class StoragePauseGate {
    private val acquired = AtomicBoolean(false)

    fun tryAcquire(): Boolean = acquired.compareAndSet(false, true)

    fun reset() {
        acquired.set(false)
    }
}
internal enum class DownloadEncryption { PLAIN, ENCRYPT, FAIL_CLOSED }

internal fun downloadEncryptionDecision(protectDownloads: Boolean, passwordSet: Boolean): DownloadEncryption =
    when {
        !protectDownloads -> DownloadEncryption.PLAIN
        passwordSet -> DownloadEncryption.ENCRYPT
        else -> DownloadEncryption.FAIL_CLOSED
    }
// SY <--
