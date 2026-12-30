package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.net.Uri
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.FeedRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.SavedSearchRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.SourceCategoriesRestorer
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.util.system.createFileInCacheDir
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch

@OptIn(ExperimentalAtomicApi::class)
@AssistedInject
class BackupRestorer(
    @Assisted private val notifier: BackupNotifier,
    @Assisted private val isSync: Boolean,
    private val context: Context,
    private val downloadCache: DownloadCache,
    private val preferenceRestorer: PreferenceRestorer,
    private val extensionStoreRestorer: ExtensionStoreRestorer,
    private val backupDecoder: BackupDecoder,
    private val sourceManager: SourceManager,
    private val stubSourceRepository: StubSourceRepository,
    // SY -->
    private val savedSearchRestorer: SavedSearchRestorer,
    private val feedRestorer: FeedRestorer,
    private val categoriesRestorerFactory: CategoriesRestorer.Factory,
    private val mangaRestorerFactory: MangaRestorer.Factory,
    private val sourceCategoriesRestorerFactory: SourceCategoriesRestorer.Factory,
    // SY <--
) {

    // SY -->
    private val categoriesRestorer = categoriesRestorerFactory.create(isSync)
    private val mangaRestorer = mangaRestorerFactory.create(isSync)
    private val sourceCategoriesRestorer = sourceCategoriesRestorerFactory.create(isSync)
    // SY <--

    @AssistedFactory
    fun interface Factory {
        fun create(notifier: BackupNotifier, isSync: Boolean): BackupRestorer
    }

    private var restoreAmount = 0
    private val restoreProgress = AtomicInt(0)
    private val errors = CopyOnWriteArrayList<Pair<Date, String>>()

    /**
     * Mapping of source ID to source name from backup data
     */
    private var sourceMapping: Map<Long, String> = emptyMap()

    private val sectionFailures = java.util.concurrent.atomic.AtomicInteger(0)

    // SY -->
    private var replacesMangaCategories = false

    // SY --> P11-102
    private var replacesTracking = false
    private var replacesMangaParts = false
    // SY <--
    // SY <--

    suspend fun restore(
        uri: Uri,
        options: RestoreOptions,
        /* SY --> */
        replacesMangaCategories: Boolean = false,
        // SY --> P11-102
        replacesTracking: Boolean = false,
        replacesMangaParts: Boolean = false,
        // SY <--
        password: CharArray? = null,
        /* SY <-- */
    ): Int {
        // SY -->
        this.replacesMangaCategories = restoreReplacesMangaCategories(isSync, options, replacesMangaCategories)
        // SY --> P11-102: a file restore never replaces these lists, whatever it was asked.
        this.replacesTracking = isSync && options.libraryEntries && replacesTracking
        this.replacesMangaParts = isSync && options.libraryEntries && replacesMangaParts
        // SY <--
        // SY <--
        val startTime = System.currentTimeMillis()

        restoreFromFile(uri, options, /* SY --> */ password /* SY <-- */)

        // Invalidate download cache to ensure UI reflects any restored downloads
        if (options.libraryEntries) {
            try {
                downloadCache.invalidateCache()
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to invalidate download cache after restore" }
            }
        }

        val time = System.currentTimeMillis() - startTime

        val logFile = writeErrorLog()

        notifier.showRestoreComplete(
            time,
            errors.size,
            logFile.parent,
            logFile.name,
            isSync,
        )
        return sectionFailures.get()
    }

    private suspend fun restoreFromFile(uri: Uri, options: RestoreOptions, /* SY --> */ password: CharArray? = null /* SY <-- */) {
        // SY -->
        // decodeMetadata reads the whole file first, so an encrypted
        // backup's password is verified here, before anything below
        // applies a single entry. A wrong password changes no data.
        val metadata = backupDecoder.decodeMetadata(uri, password)
        val (entryCount, backup) = metadata
        metadata.metadataError?.let {
            sectionFailures.incrementAndGet()
            errors.add(Date() to "Backup metadata unreadable, categories/preferences skipped: $it")
        }
        // SY <--

        // SY -->
        // Decode every entry once before applying anything: decodeMetadata
        // only skips entries, so a structurally corrupt entry in the middle
        // used to surface after earlier chunks had already committed,
        // leaving a half-restored library reported as a failed restore.
        if (options.libraryEntries) {
            var decoded = 0
            backupDecoder.decodeEntries(uri, password).collect { decoded++ }
            if (decoded != entryCount) {
                throw java.io.IOException("Invalid backup file: entry count mismatch")
            }
        }
        // SY <--
        if (entryCount == 0 && backup.backupCategories.isEmpty() &&
            backup.backupPreferences.isEmpty() && backup.backupExtensionStores.isEmpty()
        ) {
            errors.add(Date() to "Backup contains no restorable entries (empty or sync-only file)")
        }

        // Store source mapping for error messages
        val backupMaps = backup.backupSources
        sourceMapping = backupMaps.associate { it.sourceId to it.name }

        if (options.libraryEntries) {
            restoreSourceNames(backupMaps)
            restoreAmount += entryCount
        }
        if (options.categories) {
            restoreAmount += 1
        }
        // SY -->
        if (options.savedSearches) {
            restoreAmount += 1
        }
        if (options.sourceCategories) {
            restoreAmount += 1
        }
        // SY <--
        if (options.appSettings) {
            restoreAmount += 1
        }
        if (options.extensionStores) {
            restoreAmount += backup.backupExtensionStores.size
        }
        if (options.sourceSettings) {
            restoreAmount += 1
        }

        // BK18-04: one section failing must not cancel the rest.
        supervisorScope {
            val restoreCategoriesJob = if (options.categories) {
                restoreCategories(backup.backupCategories)
            } else {
                null
            }
            // SY -->
            if (options.savedSearches) {
                restoreSavedSearches(
                    backup.backupSavedSearches,
                    backup.backupFeeds,
                )
            }
            if (options.sourceCategories) {
                restoreSourceCategories(backup.backupSourceCategories)
            }
            // SY <--
            if (options.appSettings) {
                // The category definitions are passed even when restoring
                // categories is off: preference remapping only reads them
                // to translate ids by name, it creates nothing.
                restoreAppPreferences(
                    backup.backupPreferences,
                    backup.backupCategories,
                    restoreCategoriesJob,
                )
            }
            if (options.sourceSettings) {
                restoreSourcePreferences(backup.backupSourcePreferences)
            }
            if (options.libraryEntries) {
                restoreManga(
                    uri,
                    backup.backupCategories,
                    restoreCategoriesJob,
                    /* SY --> */ password, /* SY <-- */
                    options,
                )
            }
            if (options.extensionStores) {
                restoreExtensionStores(backup.backupExtensionStores)
            }

            // TODO: optionally trigger online library + tracker update
        }
    }

    // Without a stub, a source that isn't installed has no name for the next backup to write
    private suspend fun restoreSourceNames(backupSources: List<BackupSource>) {
        backupSources
            .filter { it.name.isNotBlank() || it.language.isNotBlank() }
            .filter { sourceManager.get(it.sourceId) == null }
            .forEach {
                stubSourceRepository.upsertStubSource(
                    it.sourceId,
                    language = it.language,
                    name = it.name.ifBlank { it.sourceId.toString() },
                )
            }
    }

    private fun CoroutineScope.launchSection(block: suspend CoroutineScope.() -> Unit) = launch {
        try {
            block()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            sectionFailures.incrementAndGet()
            errors.add(Date() to "Restore section failed: ${e.message}")
            logcat(LogPriority.ERROR, e) { "Restore section failed" }
        }
    }

    private fun CoroutineScope.restoreCategories(backupCategories: List<BackupCategory>) = launchSection {
        ensureActive()
        categoriesRestorer(backupCategories)

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.categories),
            progress,
            restoreAmount,
            isSync,
        )
    }

    // SY -->
    private fun CoroutineScope.restoreSavedSearches(
        backupSavedSearches: List<BackupSavedSearch>,
        backupFeeds: List<BackupFeed>,
    ) = launchSection {
        ensureActive()
        savedSearchRestorer.restoreSavedSearches(backupSavedSearches)
        feedRestorer.restoreFeeds(backupFeeds).forEach {
            errors.add(Date() to "Skipped feed: ${it.source} ${if (it.global) "global" else "source"} ${it.savedSearchName} (saved search not found)")
        }

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(SYMR.strings.saved_searches),
            progress,
            restoreAmount,
            isSync,
        )
    }
    // SY <--

    // SY -->
    private fun CoroutineScope.restoreSourceCategories(backupSourceCategories: List<BackupSourceCategory>) = launchSection {
        ensureActive()
        sourceCategoriesRestorer(backupSourceCategories)

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(SYMR.strings.source_categories),
            progress,
            restoreAmount,
            isSync,
        )
    }
    // SY <--

    private fun CoroutineScope.restoreManga(
        uri: Uri,
        backupCategories: List<BackupCategory>,
        categoriesRestoreJob: Job?,
        /* SY --> */
        password: CharArray? = null, /* SY <-- */
        options: RestoreOptions = RestoreOptions(),
    ) = launchSection {
        categoriesRestoreJob?.join()

        // SY -->
        // Merged entries go last, so the entries they reference are restored before them
        val mergedMangas = mutableListOf<BackupManga>()
        val backupMangas = flow {
            backupDecoder.decodeEntries(uri, /* SY --> */ password /* SY <-- */).collect { manga ->
                if (manga.source == MERGED_SOURCE_ID) {
                    mergedMangas += manga
                } else {
                    emit(manga)
                }
            }
            emitAll(mergedMangas.asFlow())
        }
        // SY <--

        backupMangas
            .chunkedByChapters(maxManga = 250, maxChapters = 5000)
            .collect { chunk ->
                val restoredAsBatch = try {
                    ensureActive()
                    mangaRestorer.restore(chunk, backupCategories, replacesMangaCategories, options.chapters, options.history, options.tracking, replacesTracking, replacesMangaParts)
                        .forEach { errors.add(Date() to it) }
                    true
                } catch (e: Exception) {
                    ensureActive()
                    logcat(LogPriority.WARN, e) { "Batch restore failed, retrying entry by entry" }
                    false
                }

                if (restoredAsBatch) {
                    restoreProgress.addAndFetch(chunk.size)
                } else {
                    chunk.forEach {
                        ensureActive()

                        try {
                            mangaRestorer.restore(listOf(it), backupCategories, replacesMangaCategories, options.chapters, options.history, options.tracking, replacesTracking, replacesMangaParts)
                                .forEach { warning -> errors.add(Date() to warning) }
                        } catch (e: Exception) {
                            ensureActive()
                            val sourceName = sourceMapping[it.source] ?: it.source.toString()
                            errors.add(Date() to "${it.title} [$sourceName]: ${e.message}")
                        }

                        restoreProgress.incrementAndFetch()
                    }
                }

                notifier.showRestoreProgress(chunk.last().title, restoreProgress.load(), restoreAmount, isSync)
            }
    }

    private fun CoroutineScope.restoreAppPreferences(
        preferences: List<BackupPreference>,
        categories: List<BackupCategory>?,
        categoriesRestoreJob: Job?,
    ) = launchSection {
        ensureActive()
        categoriesRestoreJob?.join()
        preferenceRestorer.restoreApp(
            preferences,
            categories,
            isSync = isSync,
        )

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.app_settings),
            progress,
            restoreAmount,
            isSync,
        )
    }

    private fun CoroutineScope.restoreSourcePreferences(preferences: List<BackupSourcePreferences>) = launchSection {
        ensureActive()
        preferenceRestorer.restoreSource(preferences)

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(MR.strings.source_settings),
            progress,
            restoreAmount,
            isSync,
        )
    }

    private fun CoroutineScope.restoreExtensionStores(
        backupExtensionStores: List<BackupExtensionStore>,
    ) = launchSection {
        backupExtensionStores
            .chunked(100)
            .forEach { chunk ->
                chunk.forEach {
                    ensureActive()

                    try {
                        extensionStoreRestorer(it)
                    } catch (e: Exception) {
                        errors.add(Date() to "Error Adding Repo: ${it.name} : ${e.message}")
                    }

                    restoreProgress.incrementAndFetch()
                }
                notifier.showRestoreProgress(
                    context.stringResource(MR.strings.extensionStores),
                    restoreProgress.load(),
                    restoreAmount,
                    isSync,
                )
            }
    }

    private fun writeErrorLog(): File {
        try {
            if (errors.isNotEmpty()) {
                // Unique per restore so the next restore/sync cannot overwrite it (P21-BK-07).
                val file = context.createFileInCacheDir(
                    "tachiris_restore_error_${System.currentTimeMillis()}.txt",
                )
                val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())

                file.bufferedWriter().use { out ->
                    errors.forEach { (date, message) ->
                        // Titles must not inject fake log lines.
                        out.write("[${sdf.format(date)}] ${message.replace(Regex("[\\r\\n]+"), " ")}\n")
                    }
                }
                return file
            }
        } catch (_: Exception) {
            // Empty
        }
        return File("")
    }
}

// SY -->
internal fun restoreReplacesMangaCategories(isSync: Boolean, options: RestoreOptions, requested: Boolean): Boolean =
    isSync && options.categories && requested
// SY <--

/** Chunks bounded by both manga count and total chapter count (DB6-11). */
private fun Flow<BackupManga>.chunkedByChapters(
    maxManga: Int,
    maxChapters: Int,
): Flow<List<BackupManga>> = flow {
    val chunk = mutableListOf<BackupManga>()
    var chapters = 0
    collect { manga ->
        val count = manga.chapters.size
        if (chunk.isNotEmpty() && (chunk.size >= maxManga || chapters + count > maxChapters)) {
            emit(chunk.toList())
            chunk.clear()
            chapters = 0
        }
        chunk += manga
        chapters += count
    }
    if (chunk.isNotEmpty()) emit(chunk.toList())
}
