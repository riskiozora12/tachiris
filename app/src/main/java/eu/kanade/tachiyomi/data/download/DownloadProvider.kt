package eu.kanade.tachiyomi.data.download

import android.content.ContentResolver
import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.displayName
import eu.kanade.tachiyomi.util.lang.Hash.md5
import eu.kanade.tachiyomi.util.storage.CbzCrypto
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.archive.archiveReader
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.displayablePath
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR
import java.io.IOException
import java.text.Normalizer

/**
 * This class is used to provide the directories where the downloads should be saved.
 * It uses the following path scheme: /<root downloads dir>/<source name>/<manga>/<chapter>
 *
 * @param context the application context.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadProvider(
    private val context: Context,
    private val storageManager: StorageManager,
    private val libraryPreferences: LibraryPreferences,
    // SY -->
    private val cbzCrypto: CbzCrypto,
    // SY <--
) {

    private val downloadsDir: UniFile?
        get() = storageManager.getDownloadsDirectory()

    /**
     * Returns the download directory for a manga. For internal use only.
     *
     * @param mangaTitle the title of the manga to query.
     * @param source the source of the manga.
     */
    internal suspend fun getMangaDir(
        mangaTitle: String,
        source: Source,
        mangaUrl: String? = null,
    ): Result<UniFile> =
        withContext(Dispatchers.IO) { createMangaDir(mangaTitle, source, mangaUrl) }

    private fun createMangaDir(mangaTitle: String, source: Source, mangaUrl: String? = null): Result<UniFile> {
        val downloadsDir = downloadsDir
        if (downloadsDir == null) {
            logcat(LogPriority.ERROR) { "Failed to create download directory" }
            return Result.failure(
                IOException(context.stringResource(MR.strings.storage_failed_to_create_download_directory)),
            )
        }

        val sourceDirName = getSourceDirName(source)
        val sourceDir = downloadsDir.createDirectory(sourceDirName)
        if (sourceDir == null) {
            val displayablePath = downloadsDir.displayablePath + "/$sourceDirName"
            logcat(LogPriority.ERROR) { "Failed to create source download directory: $displayablePath" }
            return Result.failure(
                IOException(context.stringResource(MR.strings.storage_failed_to_create_directory, displayablePath)),
            )
        }

        val mangaDirName = getMangaDirName(mangaTitle, mangaUrl, source.id)
        // DL-01: claim a pre-identity (title-only) folder by renaming it to
        // this manga's identity name, so a second same-title manga gets its
        // own folder instead of sharing this one. If the rename fails the
        // legacy folder is used as-is and lookups still find it.
        val mangaDir = if (mangaUrl != null) {
            sourceDir.findFile(mangaDirName)
                ?: getLegacyMangaDirNames(mangaTitle).firstNotNullOfOrNull { sourceDir.findFile(it) }
                    ?.also { legacy -> legacy.renameTo(mangaDirName) }
                ?: sourceDir.createDirectory(mangaDirName)
        } else {
            sourceDir.createDirectory(mangaDirName)
        }
        if (mangaDir == null) {
            val displayablePath = sourceDir.displayablePath + "/$mangaDirName"
            logcat(LogPriority.ERROR) { "Failed to create manga download directory: $displayablePath" }
            return Result.failure(
                IOException(context.stringResource(MR.strings.storage_failed_to_create_directory, displayablePath)),
            )
        }

        return Result.success(mangaDir)
    }

    /**
     * Returns the download directory for a source if it exists.
     *
     * @param source the source to query.
     */
    suspend fun findSourceDir(source: Source): UniFile? = withContext(Dispatchers.IO) {
        downloadsDir?.findFileNormalized(getSourceDirName(source))
    }

    /**
     * P22-DL-D03: SAF providers may return NFD names for folders created
     * with NFC non-ASCII names; exact findFile then misses downloads
     * everywhere except cleanup (which normalized). Fall back to a
     * normalized listing match.
     */
    private fun UniFile.findFileNormalized(name: String): UniFile? {
        findFile(name)?.let { return it }
        val normalized = normalizeDirName(name)
        return listFiles()?.firstOrNull { file ->
            file.name?.let { normalizeDirName(it) == normalized } == true
        }
    }

    /**
     * Returns the download directory for a manga if it exists.
     *
     * @param mangaTitle the title of the manga to query.
     * @param source the source of the manga.
     */
    suspend fun findMangaDir(
        mangaTitle: String,
        source: Source,
        mangaUrl: String? = null,
    ): UniFile? = withContext(Dispatchers.IO) {
        val sourceDir = findSourceDir(source) ?: return@withContext null
        // Identity name first, then title-only legacy names (including the
        // other non-ASCII-preference form) so older downloads are found
        // instead of treated as orphans.
        getValidMangaDirNames(mangaTitle, mangaUrl, source.id)
            .firstNotNullOfOrNull { sourceDir.findFile(it) }
            // P19-805: folders created with the old bare-hex encoding.
            ?: sourceDir.findFile(DiskUtil.buildValidFilenameLegacyHex(mangaTitle))
    }

    /**
     * Returns the download directory for a chapter if it exists.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param mangaTitle the title of the manga to query.
     * @param source the source of the chapter.
     */
    suspend fun findChapterDir(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        source: Source,
        mangaUrl: String? = null,
    ): UniFile? = withContext(Dispatchers.IO) {
        val mangaDir = findMangaDir(mangaTitle, source, mangaUrl)
        getValidChapterDirNames(chapterName, chapterScanlator, chapterUrl).asSequence()
            .mapNotNull { mangaDir?.findFileNormalized(it) }
            .firstOrNull()
    }

    /**
     * Returns a list of downloaded directories for the chapters that exist.
     *
     * @param chapters the chapters to query.
     * @param manga the manga of the chapter.
     * @param source the source of the chapter.
     */
    suspend fun findChapterDirs(
        chapters: List<Chapter>,
        manga: Manga,
        source: Source,
    ): Pair<UniFile?, List<UniFile>> = withContext(Dispatchers.IO) {
        val mangaDir = findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source, manga.url)
            ?: return@withContext null to emptyList()
        mangaDir to findChapterDirs(chapters, mangaDir).values.toList()
    }

    /**
     * Returns the ids of the chapters whose download directory exists.
     *
     * @param chapters the chapters to query.
     * @param manga the manga of the chapters.
     * @param source the source of the chapters.
     */
    suspend fun findDownloadedChapterIds(
        chapters: List<Chapter>,
        manga: Manga,
        source: Source,
    ): Set<Long> = withContext(Dispatchers.IO) {
        val mangaDir = findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source, manga.url) ?: return@withContext emptySet()
        // SY -->
        // Existence is not a finished download: a partial or corrupt chapter
        // must stay queueable so it can be downloaded again.
        findChapterDirs(chapters, mangaDir)
            .filterValues { isValidDownloadedChapter(it) }
            .keys
        // SY <--
    }

    // SY -->

    /**
     * Whether [file] (a chapter folder or .cbz) is a complete download.
     * Chapters downloaded with a manifest must match it exactly; older ones
     * must at least hold a contiguous run of non-empty pages, and match
     * [expectedCount] when the caller knows the real page count.
     */
    fun isValidDownloadedChapter(
        file: UniFile,
        expectedCount: Int? = null,
        requireManifest: Boolean = false,
    ): Boolean {
        return try {
            if (file.isDirectory) {
                val files = file.listFiles().orEmpty()
                val pages = files
                    .filter { it.isFile && ImageUtil.isImage(it.name) }
                    .map { DownloadValidation.PageFile(it.name!!, it.length()) }
                val manifest = files.firstOrNull { it.name == DownloadValidation.MANIFEST_FILE }
                    ?.openInputStream()?.use { DownloadValidation.parseManifest(it.readBytes().decodeToString()) }
                when {
                    manifest != null ->
                        DownloadValidation.validateAgainstManifest(pages, manifest) &&
                            (expectedCount == null || manifest.size == expectedCount)
                    requireManifest -> false
                    expectedCount != null -> DownloadValidation.validateStructural(pages, expectedCount)
                    else -> DownloadValidation.validateStructural(pages)
                }
            } else if (file.isFile && file.length() > 0) {
                file.archiveReader(context, cbzCrypto::getDecryptedPasswordCbz).use { reader ->
                    if (reader.wrongPassword == true) return@use false
                    val entryNames = reader.useEntries { entries ->
                        entries.filter { it.isFile }.map { it.name }.toList()
                    }
                    val pages = entryNames
                        .filter { ImageUtil.isImage(it) }
                        // Entry sizes are not exposed by the archive reader; the
                        // manifest name set and page contiguity are what is checked.
                        .map { DownloadValidation.PageFile(it, 1L) }
                    val manifest = if (DownloadValidation.MANIFEST_FILE in entryNames) {
                        reader.getInputStream(DownloadValidation.MANIFEST_FILE)?.use {
                            DownloadValidation.parseManifest(it.readBytes().decodeToString())
                        }
                    } else {
                        null
                    }
                    when {
                        manifest != null ->
                            pages.mapTo(HashSet()) { it.name } == manifest.mapTo(HashSet()) { it.name } &&
                                (expectedCount == null || manifest.size == expectedCount)
                        requireManifest -> false
                        expectedCount != null -> DownloadValidation.validateStructural(pages, expectedCount)
                        else -> DownloadValidation.validateStructural(pages)
                    }
                }
            } else {
                false
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Downloaded chapter failed validation: ${file.name}" }
            false
        }
    }
    // SY <--

    /**
     * Returns the download directory of each chapter that has one, keyed by chapter id.
     *
     * A chapter is looked for under every name it may have been downloaded with, with the chapters looked up in
     * parallel. On a storage access framework directory each lookup is a content resolver query, so from
     * [LIST_CHAPTER_DIRS_MIN_CHAPTERS] chapters on the directory is listed once instead and the names are matched
     * against the listing, ignoring case as the lookups do. Plain file directories are always looked up by name, as
     * their listing can leave out files another app created.
     *
     * @param chapters the chapters to query.
     * @param mangaDir the download directory of the chapters' manga.
     */
    private suspend fun findChapterDirs(chapters: List<Chapter>, mangaDir: UniFile): Map<Long, UniFile> {
        val isDocumentTree = mangaDir.uri.scheme == ContentResolver.SCHEME_CONTENT
        if (isDocumentTree && chapters.size >= LIST_CHAPTER_DIRS_MIN_CHAPTERS) {
            val chapterDirs = mangaDir.listFiles().orEmpty()
                .filter { it.name != null }
                .associateBy { normalizeDirName(it.name!!) }
            return chapters
                .mapNotNull { chapter ->
                    chapter.findDir { chapterDirs[normalizeDirName(it)] }?.let { chapter.id to it }
                }
                .toMap()
        }
        return coroutineScope {
            chapters
                .map { chapter ->
                    async(chapterDirLookupDispatcher) {
                        chapter.findDir { name -> mangaDir?.findFileNormalized(name) }?.let { chapter.id to it }
                    }
                }
                .awaitAll()
                .filterNotNull()
                .toMap()
        }
    }

    private fun Chapter.findDir(find: (String) -> UniFile?): UniFile? {
        return getValidChapterDirNames(name, scanlator, url).firstNotNullOfOrNull(find)
    }

    // SY -->

    /**
     * Returns a list of all files in manga directory
     *
     * @param chapters the chapters to query.
     * @param manga the manga of the chapter.
     * @param source the source of the chapter.
     */
    suspend fun findUnmatchedChapterDirs(
        chapters: List<Chapter>,
        manga: Manga,
        source: Source,
    ): List<UniFile> {
        val mangaDir = findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source, manga.url) ?: return emptyList()
        // The old predicate never compared the file's own name: when no chapter
        // folder existed it matched every file in the manga folder, and when
        // one existed it matched none. Compare names directly instead, over
        // every legacy/non-ASCII name a chapter may have been downloaded as.
        val validNames = chapters.flatMapTo(HashSet()) { chp ->
            getValidChapterDirNames(chp.name, chp.scanlator, chp.url).map(::normalizeDirName)
        }
        return mangaDir.listFiles().orEmpty().asList().filter { file ->
            val name = file.name ?: return@filter false
            // A _tmp folder is a partial download kept for resume, not an orphan.
            !name.endsWith(Downloader.TMP_DIR_SUFFIX) && normalizeDirName(name) !in validNames
        }
    }
    // SY <--

    /**
     * Returns the download directory name for a source.
     *
     * @param source the source to query.
     */
    fun getSourceDirName(source: Source): String {
        return DiskUtil.buildValidFilename(
            source.displayName,
            disallowNonAscii = libraryPreferences.disallowNonAsciiFilenames.get(),
        )
    }

    /**
     * Returns the download directory name for a manga.
     *
     * @param mangaTitle the title of the manga to query.
     */
    fun getMangaDirName(mangaTitle: String, mangaUrl: String? = null, sourceId: Long? = null): String {
        val disallowNonAscii = libraryPreferences.disallowNonAsciiFilenames.get()
        if (mangaUrl == null) {
            return DiskUtil.buildValidFilename(mangaTitle, disallowNonAscii = disallowNonAscii)
        }
        // DL-01: title alone collides for same-title entries on one source
        // (shared folder: wrong chapters counted downloaded, deleting one
        // deletes the other). Suffix a short hash of the manga identity;
        // the title part is truncated so the suffix always fits.
        val suffix = "_" + md5("${sourceId ?: 0}|$mangaUrl").take(8)
        return DiskUtil.buildValidFilename(
            mangaTitle,
            DiskUtil.MAX_FILE_NAME_BYTES - suffix.length,
            disallowNonAscii,
        ) + suffix
    }

    /** Title-only folder names from before identity suffixes, both non-ASCII forms. */
    fun getLegacyMangaDirNames(mangaTitle: String): List<String> {
        val disallowNonAscii = libraryPreferences.disallowNonAsciiFilenames.get()
        return listOf(disallowNonAscii, !disallowNonAscii)
            .map { DiskUtil.buildValidFilename(mangaTitle, disallowNonAscii = it) }
            .distinct()
    }

    /** Every folder name [mangaTitle] may be downloaded under, identity first. */
    fun getValidMangaDirNames(mangaTitle: String, mangaUrl: String?, sourceId: Long?): List<String> {
        if (mangaUrl == null) return getLegacyMangaDirNames(mangaTitle)
        val disallowNonAscii = libraryPreferences.disallowNonAsciiFilenames.get()
        val suffix = "_" + md5("${sourceId ?: 0}|$mangaUrl").take(8)
        val identityNames = listOf(disallowNonAscii, !disallowNonAscii).map {
            DiskUtil.buildValidFilename(mangaTitle, DiskUtil.MAX_FILE_NAME_BYTES - suffix.length, it) + suffix
        }
        return (identityNames + getLegacyMangaDirNames(mangaTitle)).distinct()
    }

    /**
     * Every name a manga's download folder may have, under either state of
     * the non-ASCII filename setting. Cleanup must match against all of
     * them: a folder created while the setting was on is hex-encoded, and
     * matching only the current name misreads it as orphaned (P10-701).
     */
    fun getMangaDirNames(mangaTitle: String): Set<String> {
        return setOf(
            DiskUtil.buildValidFilename(mangaTitle, disallowNonAscii = false),
            DiskUtil.buildValidFilename(mangaTitle, disallowNonAscii = true),
            DiskUtil.buildValidFilenameLegacyHex(mangaTitle),
        )
    }

    /**
     * Returns the chapter directory name for a chapter.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query.
     * @param chapterUrl url of the chapter to query.
     */
    fun getChapterDirName(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        disallowNonAsciiFilenames: Boolean = libraryPreferences.disallowNonAsciiFilenames.get(),
        enableChapterNameHash: Boolean = libraryPreferences.enableChapterNameHash.get(),
    ): String {
        return ChapterDirNameParts(chapterName, chapterScanlator, chapterUrl)
            .dirName(disallowNonAsciiFilenames, enableChapterNameHash)
    }

    /**
     * Returns list of names that might have been previously used as
     * the directory name for a chapter.
     * Add to this list if naming pattern ever changes.
     */
    private fun getLegacyChapterDirNames(parts: ChapterDirNameParts): Set<String> {
        val chapterNameV1 = DiskUtil.buildValidFilename(
            when {
                !parts.chapterScanlator.isNullOrBlank() -> "${parts.chapterScanlator}_${parts.chapterName}"
                else -> parts.chapterName
            },
        )

        // Generate all possible legacy directory name variations by combining
        // different states of non-ASCII filenames and chapter name hash settings.
        // This ensures that chapters downloaded under any past configuration
        // combination can still be successfully found.
        val booleanPairPermutation = listOf(false to false, false to true, true to false, true to true)
        val othersChapterDirNames = booleanPairPermutation
            .map { (disallowNonAsciiFilenames, enableChapterNameHash) ->
                parts.dirName(disallowNonAsciiFilenames, enableChapterNameHash, hashLength = 6)
            }
        val splitChapterDirNames = booleanPairPermutation
            .map { (disallowNonAsciiFilenames, enableChapterNameHash) ->
                parts.splitDirName(disallowNonAsciiFilenames, enableChapterNameHash, sanitizeScanlator = true, hashLength = 6)
            }

        // Scanlators weren't sanitized for a while. One with a "/" nested its folder, so it was never found anyway.
        val scanlator = parts.chapterScanlator
        val unsanitizedScanlatorChapterDirNames = if (scanlator != null && '/' !in scanlator) {
            booleanPairPermutation.map { (disallowNonAsciiFilenames, enableChapterNameHash) ->
                parts.splitDirName(disallowNonAsciiFilenames, enableChapterNameHash, sanitizeScanlator = false, hashLength = 6)
            }
        } else {
            emptyList()
        }

        return buildSet {
            // Chapter name without hash (unable to handle duplicate
            // chapter names)
            add(chapterNameV1)
            addAll(othersChapterDirNames)
            addAll(splitChapterDirNames)
            addAll(unsanitizedScanlatorChapterDirNames)
        }
    }

    fun isChapterDirNameChanged(oldChapter: Chapter, newChapter: Chapter): Boolean {
        return getChapterDirName(oldChapter.name, oldChapter.scanlator, oldChapter.url) !=
            getChapterDirName(newChapter.name, newChapter.scanlator, newChapter.url)
    }

    /**
     * Returns valid downloaded chapter directory names.
     *
     * @param chapter the domain chapter object.
     */
    fun getValidChapterDirNames(chapterName: String, chapterScanlator: String?, chapterUrl: String): Sequence<String> {
        val parts = ChapterDirNameParts(chapterName, chapterScanlator, chapterUrl)
        val chapterDirName = parts.dirName(
            disallowNonAscii = libraryPreferences.disallowNonAsciiFilenames.get(),
            enableHash = libraryPreferences.enableChapterNameHash.get(),
        )
        // PERF-17-06: lazy sequence; first match short-circuits legacy generation
        return sequence {
            val legacyChapterDirNames by lazy { getLegacyChapterDirNames(parts) }
            yield(chapterDirName)
            yield("$chapterDirName.cbz")
            if (chapterScanlator.isNullOrBlank()) {
                yield("_$chapterDirName")
                yield("_$chapterDirName.cbz")
            } else {
                yield(DiskUtil.buildValidFilename(chapterName))
            }
            legacyChapterDirNames.forEach {
                yield(it)
                yield("$it.cbz")
            }
        }
    }
}

// SAF providers may hand back decomposed (NFD) names for folders created with
// composed (NFC) non-ASCII titles; compare in one form so they are not orphans.
internal fun normalizeDirName(name: String): String =
    Normalizer.normalize(name, Normalizer.Form.NFC).lowercase()

private const val LIST_CHAPTER_DIRS_MIN_CHAPTERS = 8 // UND-17-09: one SAF listing beats ~8 findFile per chapter

private const val CHAPTER_DIR_LOOKUP_PARALLELISM = 8

private val chapterDirLookupDispatcher = Dispatchers.IO.limitedParallelism(CHAPTER_DIR_LOOKUP_PARALLELISM)

/**
 * The parts of a chapter's directory name, each computed once however many name variations are built from them.
 */
private class ChapterDirNameParts(chapterName: String, chapterScanlator: String?, private val chapterUrl: String) {

    /** The chapter name, or a placeholder when it's blank. */
    val chapterName = chapterName.ifBlank { "Chapter" }

    /** Chapters without a scanlator store it as empty, while downloaded folders were named from a missing one. */
    val chapterScanlator = chapterScanlator?.ifBlank { null }

    // P26-803: 12 hex (48-bit); 6-hex names remain findable via legacy variants.
    private fun hashSuffix(length: Int) = "_${md5(chapterUrl).take(length)}"

    private val sanitizedScanlator by lazy(LazyThreadSafetyMode.NONE) {
        chapterScanlator?.let { DiskUtil.buildValidFilename(it) }
    }

    private val validDirNames = arrayOfNulls<String>(4)

    private val validChapterNames = arrayOfNulls<String>(2)

    fun dirName(disallowNonAscii: Boolean, enableHash: Boolean, hashLength: Int = 12): String {
        val index = (if (disallowNonAscii) 1 else 0) + if (hashLength > 6) 2 else 0
        val dirName = validDirNames[index]
            // The scanlator and the name are made valid together, as every version before 0.21.0 did
            ?: DiskUtil.buildValidFilename(
                if (chapterScanlator.isNullOrBlank()) chapterName else "${chapterScanlator}_$chapterName",
                DiskUtil.MAX_FILE_NAME_BYTES - (hashLength + 5),
                disallowNonAscii,
            )
                .also { validDirNames[index] = it }
        return if (enableHash) dirName + hashSuffix(hashLength) else dirName
    }

    /**
     * The name 0.21.0 and 0.21.1 gave a chapter, which made only the chapter name valid and so differs for names
     * starting with a space or dot, long names, and non-ASCII scanlators.
     */
    fun splitDirName(disallowNonAscii: Boolean, enableHash: Boolean, sanitizeScanlator: Boolean, hashLength: Int = 12): String {
        return buildString {
            if (!chapterScanlator.isNullOrBlank()) {
                // A "/" in the scanlator would otherwise nest the chapter in a folder of its own
                append(if (sanitizeScanlator) sanitizedScanlator else chapterScanlator)
                append("_")
            }
            append(validChapterName(disallowNonAscii))
            if (enableHash) append(hashSuffix(hashLength))
        }
    }

    private fun validChapterName(disallowNonAscii: Boolean): String {
        val index = if (disallowNonAscii) 1 else 0
        return validChapterNames[index]
            // Subtract 7 bytes for hash and underscore, 4 bytes for .cbz
            ?: DiskUtil.buildValidFilename(chapterName, DiskUtil.MAX_FILE_NAME_BYTES - 11, disallowNonAscii)
                .also { validChapterNames[index] = it }
    }
}
