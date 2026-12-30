package eu.kanade.tachiyomi.data.backup.create

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.BackupEncryption
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.BackupWriter
import eu.kanade.tachiyomi.data.backup.create.creators.CategoriesBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.ExtensionStoresBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.FeedBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SavedSearchBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SourceCategoriesBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SourcesBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import okio.buffer
import okio.gzip
import okio.sink
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetMergedManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.i18n.MR
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Clock

@AssistedInject
class BackupCreator(
    @Assisted private val isAutoBackup: Boolean,
    private val context: Context,
    private val parser: ProtoBuf,
    private val getFavorites: GetFavorites,
    private val backupPreferences: BackupPreferences,
    private val mangaRepository: MangaRepository,
    private val categoriesBackupCreator: CategoriesBackupCreator,
    private val mangaBackupCreator: MangaBackupCreator,
    private val preferenceBackupCreator: PreferenceBackupCreator,
    private val extensionStoresBackupCreator: ExtensionStoresBackupCreator,
    private val sourcesBackupCreator: SourcesBackupCreator,
    private val backupFileValidator: BackupFileValidator,
    // SY -->
    private val savedSearchBackupCreator: SavedSearchBackupCreator,
    private val feedBackupCreator: FeedBackupCreator,
    private val sourceCategoriesBackupCreator: SourceCategoriesBackupCreator,
    private val getMergedManga: GetMergedManga,
    // SY <--
) {
    @AssistedFactory
    fun interface Factory {
        fun create(isAutoBackup: Boolean): BackupCreator
    }

    suspend fun backup(
        uri: Uri,
        options: BackupOptions,
        // SY -->
        password: CharArray? = null,
        pruneProtectedUri: String? = null,
        // SY <--
    ): String {
        var file: UniFile? = null
        var manualInitialLength = -1L
        var installed = false
        var tempFile: File? = null
        // SY -->
        var encryptedTempFile: File? = null
        var verifyTempFile: File? = null
        // SY <--
        try {
            val dir = if (isAutoBackup) UniFile.fromUri(context, uri) else null
            // The auto-backup destination is only created once the backup
            // is written and validated below: creating it up front left an
            // empty file with a final name behind whenever the process died
            // mid-encode, and that empty file then took a retention slot.
            if (!isAutoBackup) {
                file = UniFile.fromUri(context, uri)
                if (file == null || !file.isFile) {
                    throw IllegalStateException(context.stringResource(MR.strings.create_backup_file_error))
                }
                manualInitialLength = file.length()
            }

            val nonFavoriteManga = if (options.readEntries) mangaRepository.getReadMangaNotInLibrary() else emptyList()
            // SY -->
            // Every merged constituent, favorite or not, so a restored
            // merged entry never loses a source the backup referenced.
            val mergedManga = getMergedManga.await()
            // SY <--
            val mangaToBackup =
                (getFavorites.await() + nonFavoriteManga /* SY --> */ + mergedManga).distinctBy { it.id } /* SY <-- */
            // BK18-03: snapshot metadata before streaming entries, so edits
            // during a long backup cannot orphan assignments/references.
            val metadata = Backup(
                backupManga = emptyList(),
                backupCategories = backupCategories(options),
                backupSources = backupSources(
                    mangaToBackup.mapTo(mutableSetOf()) { it.source }.also { sourceIds ->
                        backupSavedSearches(options).forEach { sourceIds += it.source }
                        backupFeeds(options).forEach { sourceIds += it.source }
                        backupSourceCategories(options).forEach { sourceIds += it.sourceIds }
                    },
                ),
                backupPreferences = backupAppPreferences(options),
                backupExtensionStores = backupExtensionStores(options),
                backupSourcePreferences = backupSourcePreferences(options),
                backupSavedSearches = backupSavedSearches(options),
                backupFeeds = backupFeeds(options),
                backupSourceCategories = backupSourceCategories(options),
                schemaVersion = 1,
            )
            val backupManga = backupMangas(mangaToBackup, options)

            // Write to a temp file first and only overwrite the destination once
            // the backup is complete and validated. Truncating the destination up
            // front destroyed the previous backup whenever encoding failed.
            val tmp = File.createTempFile("backup-", ".tachibk", context.cacheDir)
                .also { tempFile = it }
            FileOutputStream(tmp).sink().gzip().buffer().use {
                val writer = BackupWriter(it, parser)
                val sourceIds = mutableSetOf<Long>()
                backupManga.collect { manga ->
                    writer.writeEntry(manga)
                    sourceIds += manga.source
                    manga.mergedEntries.forEach { sourceIds += it.mangaSourceId }
                }
                writer.writeMetadata(metadata)
                if (writer.isEmpty) {
                    throw EmptyBackupException(context.stringResource(MR.strings.empty_backup_error))
                }
            }
            // Make sure it's a valid backup file before touching the destination
            backupFileValidator.validate(Uri.fromFile(tmp))

            // SY -->
            // Optional password encryption wraps the validated plain
            // backup. The encrypted file is decrypted and validated
            // again before it replaces anything, so a backup that
            // cannot be opened with its password is never written.
            val outputFile = if (password == null || password.isEmpty()) {
                tmp
            } else {
                // One extra copy at a time, with a free-space check first (P21-BK-09).
                val usable = context.cacheDir.usableSpace
                if (usable in 1 until tmp.length() * 2 + 1024 * 1024) {
                    throw IllegalStateException("Not enough free space to encrypt the backup")
                }
                val encrypted = File.createTempFile("backup-enc-", ".tachibk", context.cacheDir)
                    .also { encryptedTempFile = it }
                tmp.inputStream().use { input ->
                    FileOutputStream(encrypted).use { output ->
                        BackupEncryption.encrypt(input, output, password)
                    }
                }
                tmp.delete()
                // Validate the encrypted file directly; no decrypted verify copy.
                backupFileValidator.validate(Uri.fromFile(encrypted), password)
                encrypted
            }
            // SY <--

            if (isAutoBackup) {
                file = dir?.createFile(getFilename())
                if (file == null || !file.isFile) {
                    throw IllegalStateException(context.stringResource(MR.strings.create_backup_file_error))
                }
                manualInitialLength = file.length()
            }
            writeValidatedBackup(outputFile, file!!)
            installed = true

            if (isAutoBackup) {
                // BK18-05: prune/timestamp failure must not delete the new backup.
                runCatching {
                    val allBackupFiles = dir?.listFiles { _, filename -> FILENAME_REGEX.matches(filename) }.orEmpty()
                    // Empty leftovers must not take a retention slot.
                    allBackupFiles.filter { it.length() == 0L }.forEach { it.delete() }
                    val backupFiles = allBackupFiles.filter { it.length() > 0L }
                    val protectedNames = setOfNotNull(pruneProtectedUri?.let { protectedBackupName(it) })
                    val toPrune = autoBackupFilesToPrune(backupFiles.mapNotNull { it.name }, protectedNames).toSet()
                    backupFiles
                        .filter { it.name in toPrune }
                        .forEach { old ->
                            if (!old.delete()) {
                                logcat(LogPriority.WARN) { "Failed to prune old auto-backup ${old.name}" }
                            }
                        }
                    backupPreferences.lastAutoBackupTimestamp.set(Clock.System.now().toEpochMilliseconds())
                }.onFailure { logcat(LogPriority.ERROR, it) { "Auto-backup prune failed" } }
            }

            return file.uri.toString()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            // Only an auto-backup file was newly created by us; a manual backup
            // destination is the user's existing file and must survive failures.
            // A manual document the picker just created empty is ours to remove.
            if (!installed && (isAutoBackup || (manualInitialLength == 0L && file?.length() == 0L))) {
                file?.delete()
            }
            throw e
        } finally {
            tempFile?.delete()
            // SY -->
            encryptedTempFile?.delete()
            verifyTempFile?.delete()
            // SY <--
        }
    }

    /**
     * Puts the validated temp backup in place without destroying the previous
     * backup first. A plain-file destination gets a temp sibling + rename, so
     * the old file is replaced in one step. A SAF document destination cannot
     * have siblings created next to it (the grant covers only that document),
     * so the old content is copied aside first and restored if the write
     * fails partway.
     */
    /** Opens [file] truncated: SAF needs explicit "wt", the cast-and-truncate trick silently no-ops. */
    private fun openTruncating(file: UniFile): java.io.OutputStream {
        val uri = file.uri
        return if (uri.scheme == "content") {
            context.contentResolver.openOutputStream(uri, "wt")
                ?: throw IllegalStateException("Cannot open backup destination")
        } else {
            file.openOutputStream().also {
                (it as? FileOutputStream)?.channel?.truncate(0)
            }
        }
    }

    private fun writeValidatedBackup(tmp: File, file: UniFile) {
        val uri = file.uri
        if (uri.scheme == "file" && uri.path != null) {
            val dest = File(uri.path!!)
            val sibling = File(dest.parentFile, dest.name + ".tmp-" + System.nanoTime())
            try {
                tmp.inputStream().use { input ->
                    FileOutputStream(sibling).use { output ->
                        input.copyTo(output)
                        output.fd.sync()
                    }
                }
                if (!sibling.renameTo(dest)) {
                    // Some filesystems refuse rename-over; only then fall back
                    // to replacing the destination in place.
                    sibling.inputStream().use { input ->
                        FileOutputStream(dest).use { output -> input.copyTo(output) }
                    }
                }
            } finally {
                sibling.delete()
            }
            return
        }

        var oldCopy: File? = null
        try {
            if (file.length() > 0) {
                val copy = File.createTempFile("backup-old-", ".tachibk", context.cacheDir)
                oldCopy = copy
                file.openInputStream().use { input ->
                    copy.outputStream().use { output -> input.copyTo(output) }
                }
            }
            try {
                openTruncating(file)
                    .use { output ->
                        tmp.inputStream().use { input -> input.copyTo(output) }
                    }
                if (file.length() != tmp.length()) {
                    throw IllegalStateException("Backup write incomplete: ${file.length()} of ${tmp.length()} bytes")
                }
            } catch (e: Exception) {
                // Roll the previous backup back; a half-written destination
                // must never be what remains.
                val previousCopy = oldCopy
                if (previousCopy != null) {
                    runCatching {
                        openTruncating(file)
                            .use { output ->
                                previousCopy.inputStream().use { input -> input.copyTo(output) }
                            }
                    }.onFailure { logcat(LogPriority.ERROR, it) { "Failed to restore previous backup" } }
                }
                throw e
            }
        } finally {
            oldCopy?.delete()
        }
    }

    suspend fun backupCategories(options: BackupOptions): List<BackupCategory> {
        if (!options.categories) return emptyList()

        return categoriesBackupCreator()
    }

    fun backupMangas(mangas: List<Manga>, options: BackupOptions, categoryOrderById: Map<Long, Long>? = null): Flow<BackupManga> {
        if (!options.libraryEntries) return emptyFlow()

        return mangaBackupCreator(mangas, options, categoryOrderById)
    }

    suspend fun backupSources(sourceIds: Set<Long>): List<BackupSource> {
        return sourcesBackupCreator(sourceIds)
    }

    suspend fun backupAllSources(extraIds: Set<Long> = emptySet()): List<BackupSource> =
        sourcesBackupCreator.all(extraIds)

    fun backupAppPreferences(options: BackupOptions): List<BackupPreference> {
        if (!options.appSettings) return emptyList()

        return preferenceBackupCreator.createApp(includePrivatePreferences = options.privateSettings)
    }

    suspend fun backupExtensionStores(options: BackupOptions): List<BackupExtensionStore> {
        if (!options.extensionStores) return emptyList()

        return extensionStoresBackupCreator()
    }

    suspend fun backupSourcePreferences(options: BackupOptions): List<BackupSourcePreferences> {
        if (!options.sourceSettings) return emptyList()

        return preferenceBackupCreator.createSource(includePrivatePreferences = options.privateSettings)
    }

    // SY -->
    suspend fun backupSavedSearches(options: BackupOptions): List<BackupSavedSearch> {
        if (!options.savedSearches) return emptyList()

        return savedSearchBackupCreator()
    }

    suspend fun backupFeeds(options: BackupOptions): List<BackupFeed> {
        if (!options.savedSearches) return emptyList()

        return feedBackupCreator()
    }

    suspend fun backupSourceCategories(options: BackupOptions): List<BackupSourceCategory> {
        if (!options.sourceCategories) return emptyList()

        return sourceCategoriesBackupCreator()
    }
    // SY <--

    companion object {
        private const val MAX_AUTO_BACKUPS: Int = 4
        private val FILENAME_REGEX =
            """${Regex.escape(BuildConfig.APPLICATION_ID)}_\d{4}-\d{2}-\d{2}_\d{2}-\d{2}(-\d{2})?(-\d{3})?\.tachibk""".toRegex()

        // SY -->

        /**
         * Where automatic snapshots go when the user never picked a
         * storage folder: app-specific external storage (visible in a
         * file manager under Android/data), falling back to internal
         * storage. A pre-update or pre-restore snapshot must not be
         * skipped just because no folder was ever set.
         */
        fun fallbackAutomaticBackupsDir(context: Context): Uri {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            val dir = File(base, "automatic-backups")
            dir.mkdirs()
            return Uri.fromFile(dir)
        }
        // SY <--

        internal fun autoBackupFilesToPrune(
            names: Collection<String>,
            protectedNames: Set<String>,
        ): List<String> {
            return names
                .sortedDescending()
                .drop(MAX_AUTO_BACKUPS)
                .filter { it !in protectedNames }
        }

        /** File name a backup [uri] points at, for plain-file and SAF document uris. */
        internal fun protectedBackupName(uri: String): String? {
            if (uri.isBlank()) return null
            val decoded = try {
                java.net.URLDecoder.decode(uri, "UTF-8")
            } catch (e: Exception) {
                uri
            }
            return decoded
                .substringAfterLast('/')
                .substringAfterLast(':')
                .takeIf { it.isNotBlank() }
        }

        fun latestAutomaticBackupUri(context: Context, baseStorageDirectory: String): Uri? {
            val dirs = listOfNotNull(
                baseStorageDirectory.takeIf { it.isNotBlank() }?.let { Uri.parse(it) },
                fallbackAutomaticBackupsDir(context),
            )
            return dirs.asSequence()
                .mapNotNull { UniFile.fromUri(context, it) }
                .flatMap { dir -> dir.listFiles().orEmpty().asSequence() }
                .filter {
                    it.isFile && it.length() > 0 &&
                        it.name?.let { name -> FILENAME_REGEX.matches(name) } == true
                }
                .maxByOrNull { it.name.orEmpty() }
                ?.uri
        }

        fun getFilename(encrypted: Boolean = false): String {
            val date = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss-SSS", Locale.ENGLISH).format(Date())
            return "${BuildConfig.APPLICATION_ID}_$date.tachibk" + if (encrypted) ".enc" else ""
        }
    }
}

/** The library has nothing to back up; callers that snapshot before a risky operation may proceed. */
class EmptyBackupException(message: String) : IllegalStateException(message)
