package tachiyomi.source.local

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import eu.kanade.tachiyomi.util.storage.CbzCrypto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import logcat.LogPriority
import mihon.core.archive.ArchiveLimitExceededException
import mihon.core.archive.ArchiveLimits
import mihon.core.archive.EpubReader
import mihon.core.archive.LimitedInputStream
import mihon.core.archive.ZipWriter
import mihon.core.archive.archiveReader
import mihon.core.archive.copyToLimited
import mihon.core.archive.readBytesLimited
import nl.adaptivity.xmlutil.core.AndroidXmlReader
import nl.adaptivity.xmlutil.serialization.XML
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.core.metadata.comicinfo.ComicInfoPublishingStatus
import tachiyomi.core.metadata.comicinfo.copyFromComicInfo
import tachiyomi.core.metadata.comicinfo.getComicInfo
import tachiyomi.core.metadata.comicinfo.toScanlators
import tachiyomi.core.metadata.tachiyomi.parseLegacyMangaDetails
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.source.local.filter.OrderBy
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.metadata.fillMetadata
import java.io.InputStream
import java.nio.charset.StandardCharsets
import kotlin.time.Duration.Companion.days
import tachiyomi.domain.source.model.Source as DomainSource

// SY -->
fun interface LocalSourceAllowHiddenFiles {
    fun get(): Boolean
}
// SY <--

@Inject
@SingleIn(AppScope::class)
class LocalSource(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
    private val coverManager: LocalCoverManager,
    // SY -->
    private val localSourceAllowHiddenFiles: LocalSourceAllowHiddenFiles,
    private val cbzCrypto: CbzCrypto,
    // SY <--
    private val xml: XML,
) : Source, UnmeteredSource {

    @Suppress("PrivatePropertyName")
    private val PopularFilters = FilterList(OrderBy.Popular(context))

    @Suppress("PrivatePropertyName")
    private val LatestFilters = FilterList(OrderBy.Latest(context))

    override val name: String = context.stringResource(MR.strings.local_source)

    override val id: Long = ID

    override val language: String = "und"

    override fun toString() = name

    override val supportsLatest: Boolean = true

    // Browse related
    override suspend fun getPopularManga(page: Int) = getSearchManga(page, "", PopularFilters)

    override suspend fun getLatestUpdates(page: Int) = getSearchManga(page, "", LatestFilters)

    private fun effectiveLastModified(dir: com.hippo.unifile.UniFile): Long =
        maxOf(dir.lastModified(), dir.listFiles()?.maxOfOrNull { it.lastModified() } ?: 0L)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage = withContext(
        Dispatchers.IO,
    ) {
        val lastModifiedLimit = if (filters === LatestFilters) {
            System.currentTimeMillis() - LATEST_THRESHOLD
        } else {
            0L
        }
        // SY -->
        val allowLocalSourceHiddenFolders = localSourceAllowHiddenFiles.get()
        // SY <--

        var mangaDirs = fileSystem.getFilesInBaseDirectory()
            // Filter out files that are hidden and is not a folder
            .filter {
                it.isDirectory &&
                    /* SY --> */ (
                        !it.name.orEmpty().startsWith('.') ||
                            allowLocalSourceHiddenFolders
                        ) /* SY <-- */
            }
            .distinctBy { it.name }
            .filter {
                if (lastModifiedLimit == 0L && query.isBlank()) {
                    true
                } else if (lastModifiedLimit == 0L) {
                    it.name.orEmpty().contains(query, ignoreCase = true) ||
                        // Also match the ComicInfo series title shown in the library (P23-CBZ-10)
                        runCatching {
                            it.findFile(COMIC_INFO_FILE)?.openInputStream()?.use { stream ->
                                stream.readBytes().decodeToString()
                                    .contains(query, ignoreCase = true)
                            } ?: false
                        }.getOrDefault(false)
                } else {
                    (query.isBlank() || it.name.orEmpty().contains(query, ignoreCase = true)) && effectiveLastModified(it) >= lastModifiedLimit
                }
            }

        filters.forEach { filter ->
            if (filter is OrderBy) {
                // The dialog selection (0=Title, 1=Date) decides, not the filter class (P23-CBZ-04)
                val ascending = filter.state?.ascending ?: true
                mangaDirs = when (filter.state?.index ?: 0) {
                    1 -> if (ascending) {
                        mangaDirs.sortedBy(UniFile::lastModified)
                    } else {
                        mangaDirs.sortedByDescending(UniFile::lastModified)
                    }
                    else -> if (ascending) {
                        mangaDirs.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name.orEmpty() })
                    } else {
                        mangaDirs.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.name.orEmpty() })
                    }
                }
            }
        }

        // PERF-17-02: page the result; covers only for this page, bounded parallelism
        val pageSize = 100
        val from = ((page - 1).coerceAtLeast(0)) * pageSize
        val pageDirs = mangaDirs.drop(from).take(pageSize)
        val coverDispatcher = Dispatchers.IO.limitedParallelism(8)
        val mangas = pageDirs
            .map { mangaDir ->
                async(coverDispatcher) {
                    SManga.create().apply {
                        title = mangaDir.name.orEmpty()
                        url = mangaDir.name.orEmpty()

                        // Try to find the cover
                        coverManager.find(mangaDir.name.orEmpty())?.let {
                            thumbnail_url = it.uri.toString()
                        }
                    }
                }
            }
            .awaitAll()

        MangasPage(mangas, from + pageDirs.size < mangaDirs.size)
    }

    // SY -->
    fun updateMangaInfo(manga: SManga) {
        val mangaDirFiles = fileSystem.getFilesInMangaDirectory(manga.url)
        val existingFile = mangaDirFiles
            .firstOrNull { it.name == COMIC_INFO_FILE }
        val comicInfoArchiveFile = mangaDirFiles.firstOrNull { it.name == COMIC_INFO_ARCHIVE }
        val comicInfoArchiveReader = comicInfoArchiveFile?.archiveReader(context, cbzCrypto::getDecryptedPasswordCbz)
        val existingComicInfo =
            (existingFile?.openInputStream() ?: comicInfoArchiveReader?.getInputStream(COMIC_INFO_FILE))?.use {
                // SY -->
                val limited = LimitedInputStream(it, ArchiveLimits.MAX_METADATA_BYTES, COMIC_INFO_FILE)
                // SY <--
                AndroidXmlReader(/* SY --> */limited/* SY <-- */, StandardCharsets.UTF_8.name()).use { xmlReader ->
                    xml.decodeFromReader<ComicInfo>(xmlReader)
                }
            }
        val newComicInfo = if (existingComicInfo != null) {
            manga.run {
                existingComicInfo.copy(
                    series = ComicInfo.Series(title),
                    summary = description?.let { ComicInfo.Summary(it) },
                    writer = author?.let { ComicInfo.Writer(it) },
                    penciller = artist?.let { ComicInfo.Penciller(it) },
                    // Artist is consolidated into penciller; stale sub-fields would
                    // resurrect a cleared/changed artist on refresh (P23-CBZ-02)
                    inker = null,
                    colorist = null,
                    letterer = null,
                    coverArtist = null,
                    genre = genre?.let { ComicInfo.Genre(it) },
                    publishingStatus = ComicInfo.PublishingStatusTachiyomi(
                        ComicInfoPublishingStatus.toComicInfoValue(status.toLong()),
                    ),
                )
            }
        } else {
            manga.getComicInfo()
        }

        fileSystem.getMangaDirectory(manga.url)?.let { dir ->
            val encrypted = comicInfoArchiveReader?.encrypted ?: false
            copyComicInfoFile(
                xml.encodeToString(ComicInfo.serializer(), newComicInfo).byteInputStream(),
                dir,
                encrypted,
            )
            // Don't leave plaintext metadata beside the encrypted copy
            if (encrypted) existingFile?.delete()
        }
        comicInfoArchiveReader?.close()
    }
    // SY <--

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = SMangaUpdate(
        manga = { if (fetchDetails) getMangaDetails(manga) else manga },
        chapters = { if (fetchChapters) getChapterList(manga) else chapters },
    )

    // Manga details related
    private suspend fun getMangaDetails(manga: SManga): SManga = withContext(Dispatchers.IO) {
        coverManager.find(manga.url)?.let {
            manga.thumbnail_url = it.uri.toString()
        }

        // Augment manga details based on metadata files
        try {
            val mangaDir = fileSystem.getMangaDirectory(manga.url) ?: error("${manga.url} is not a valid directory")
            val mangaDirFiles = mangaDir.listFiles().orEmpty()

            val comicInfoFile = mangaDirFiles
                .firstOrNull { it.name == COMIC_INFO_FILE }
            val noXmlFile = mangaDirFiles
                .firstOrNull { it.name == ".noxml" }
            // SY -->
            // Only a file that really is the old details format counts; any
            // other .json in the folder belongs to another app and stays.
            val legacyJsonDetails by lazy {
                mangaDirFiles
                    .filter { it.extension == "json" && it.length() in 1..MAX_LEGACY_DETAILS_BYTES }
                    .sortedByDescending { it.name == "details.json" }
                    .firstNotNullOfOrNull { file ->
                        val details = file.openInputStream().use { stream ->
                            parseLegacyMangaDetails(LimitedInputStream(stream, ArchiveLimits.MAX_METADATA_BYTES, "legacy manga details").readBytes().decodeToString())
                        }
                        details?.let { file to it }
                    }
            }
            // SY <--
            // SY -->
            val comicInfoArchiveFile = mangaDirFiles
                .firstOrNull { it.name == COMIC_INFO_ARCHIVE }
            // SY <--

            when {
                // SY -->
                // Encrypted .cbm wins over plain ComicInfo.xml when both exist (P23-CBZ-03)
                comicInfoArchiveFile != null -> {
                    noXmlFile?.delete()

                    comicInfoArchiveFile.archiveReader(context, cbzCrypto::getDecryptedPasswordCbz).use { reader ->
                        reader.getInputStream(COMIC_INFO_FILE)
                            ?.let { setMangaDetailsFromComicInfoFile(it, manga) }
                    }
                }
                // SY <--
                // Top level ComicInfo.xml
                comicInfoFile != null -> {
                    noXmlFile?.delete()
                    setMangaDetailsFromComicInfoFile(comicInfoFile.openInputStream(), manga)
                }

                // Old custom JSON format
                // TODO: remove support for this entirely after a while
                legacyJsonDetails != null -> {
                    val (legacyJsonDetailsFile, details) = legacyJsonDetails!!
                    details.run {
                        title?.let { manga.title = it }
                        author?.let { manga.author = it }
                        artist?.let { manga.artist = it }
                        description?.let { manga.description = it }
                        genre?.let { manga.genres = it }
                        status?.let { manga.status = it }
                    }
                    // Replace with ComicInfo.xml file. The legacy file is
                    // deleted only once the replacement is fully written and
                    // closed, so a failed write cannot lose both copies.
                    val comicInfo = manga.getComicInfo()
                    val comicInfoFile = mangaDir.createFile(COMIC_INFO_FILE)
                    if (comicInfoFile != null) {
                        comicInfoFile.openOutputStream().use {
                            val comicInfoString = xml.encodeToString(ComicInfo.serializer(), comicInfo)
                            it.write(comicInfoString.toByteArray())
                        }
                        legacyJsonDetailsFile.delete()
                    }
                }

                // Copy ComicInfo.xml from chapter archive to top level if found
                noXmlFile == null -> {
                    val chapterArchives = mangaDirFiles.filter(Archive::isSupported)

                    val copiedFile = copyComicInfoFileFromChapters(chapterArchives, mangaDir)

                    // SY -->
                    if (copiedFile != null && copiedFile.name != COMIC_INFO_ARCHIVE) {
                        setMangaDetailsFromComicInfoFile(copiedFile.openInputStream(), manga)
                    } else if (copiedFile != null && copiedFile.name == COMIC_INFO_ARCHIVE) {
                        copiedFile.archiveReader(context, cbzCrypto::getDecryptedPasswordCbz).use { reader ->
                            reader.getInputStream(COMIC_INFO_FILE)
                                ?.let { setMangaDetailsFromComicInfoFile(it, manga) }
                        }
                    } // SY <--
                    else {
                        // Avoid re-scanning
                        mangaDir.createFile(".noxml")
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e // P26-806
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Error setting manga details from local metadata for ${manga.title}" }
        }

        return@withContext manga
    }

    private fun <T> getComicInfoForChapter(chapter: UniFile, block: (InputStream, /* SY --> */ Boolean /* SY <-- */) -> T): T? {
        return if (chapter.isDirectory) {
            chapter.findFile(COMIC_INFO_FILE)?.let { file ->
                file.openInputStream().use {
                    block(it, /* SY --> */ false /* SY <-- */)
                }
            }
        } else {
            chapter.archiveReader(context, cbzCrypto::getDecryptedPasswordCbz).use { reader ->
                reader.getInputStream(COMIC_INFO_FILE)?.use {
                    block(it, /* SY --> */ reader.encrypted /* SY <-- */)
                }
            }
        }
    }

    private fun copyComicInfoFileFromChapters(chapterArchives: List<UniFile>, folder: UniFile): UniFile? {
        for (chapter in chapterArchives) {
            val file = getComicInfoForChapter(chapter) f@{ stream, /* SY --> */ encrypted /* SY <-- */ ->
                return@f copyComicInfoFile(stream, folder, /* SY --> */ encrypted /* SY <-- */)
            }
            if (file != null) return file
        }
        return null
    }

    private fun copyComicInfoFile(
        comicInfoFileStream: InputStream,
        folder: UniFile,
        // SY -->
        encrypt: Boolean,
        // SY <--
    ): UniFile? {
        // SY -->
        // A4C2-01: never copy/parse an unbounded ComicInfo entry; a bomb
        // chapter is skipped and its partial file removed, not left behind.
        try {
            if (encrypt) {
                val comicInfoArchiveFile = folder.createFile(COMIC_INFO_ARCHIVE)
                try {
                    comicInfoArchiveFile?.let { archive ->
                        ZipWriter(context, archive, encryptInfo = { ZipWriter.EncryptInfo(cbzCrypto.getPreferredEncryptionAlgo(), cbzCrypto.getDecryptedPasswordCbz()) }).use { writer ->
                            writer.write(
                                comicInfoFileStream.use {
                                    it.readBytesLimited(ArchiveLimits.MAX_METADATA_BYTES, COMIC_INFO_FILE)
                                },
                                COMIC_INFO_FILE,
                            )
                        }
                    }
                } catch (e: ArchiveLimitExceededException) {
                    comicInfoArchiveFile?.delete()
                    throw e
                }
                return comicInfoArchiveFile
            } else {
                val comicInfoFile = folder.createFile(COMIC_INFO_FILE)
                try {
                    comicInfoFile?.openOutputStream()?.use { outputStream ->
                        comicInfoFileStream.use {
                            it.copyToLimited(outputStream, ArchiveLimits.MAX_METADATA_BYTES, COMIC_INFO_FILE)
                        }
                    }
                } catch (e: ArchiveLimitExceededException) {
                    comicInfoFile?.delete()
                    throw e
                }
                return comicInfoFile
            }
        } catch (e: ArchiveLimitExceededException) {
            logcat(LogPriority.WARN, e) { "Skipping oversized $COMIC_INFO_FILE" }
            return null
        }
        // SY <--
    }

    private fun parseComicInfo(stream: InputStream): ComicInfo {
        // SY -->
        val limited = LimitedInputStream(stream, ArchiveLimits.MAX_METADATA_BYTES, COMIC_INFO_FILE)
        // SY <--
        return AndroidXmlReader(/* SY --> */limited/* SY <-- */, StandardCharsets.UTF_8.name()).use {
            xml.decodeFromReader<ComicInfo>(it)
        }
    }

    private fun setMangaDetailsFromComicInfoFile(stream: InputStream, manga: SManga) {
        manga.copyFromComicInfo(parseComicInfo(stream))
    }

    private fun setChapterDetailsFromComicInfoFile(stream: InputStream, chapter: SChapter) {
        val comicInfo = parseComicInfo(stream)

        comicInfo.title?.let { chapter.name = it.value }
        comicInfo.number?.value?.let { chapter.number = it.trim() }
        comicInfo.volume?.value?.let { chapter.volume = it.trim() }
        comicInfo.languageISO?.value?.trim()?.takeIf { it.isNotEmpty() }?.let { chapter.language = it }
        comicInfo.translator?.let { chapter.scanlators = it.toScanlators() }

        // only bother with partial dates if the year is not null, abandon date parsing otherwise
        val year = comicInfo.year?.value?.takeIf { it > 0 }?.toString()?.padStart(4, '0') ?: return
        val month = (comicInfo.month?.value?.coerceIn(1, 12) ?: 1).toString().padStart(2, '0')
        val day = (comicInfo.day?.value?.coerceIn(1, 31) ?: 1).toString().padStart(2, '0')

        val dateInstant = try {
            LocalDate.parse("$year-$month-$day").atStartOfDayIn(TimeZone.currentSystemDefault())
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            null
        }
        dateInstant?.let { chapter.date_upload = it.toEpochMilliseconds() }
    }

    // Chapters
    private suspend fun getChapterList(manga: SManga): List<SChapter> = withContext(Dispatchers.IO) {
        // Inaccessible directory must not look like an empty chapter list,
        // or sync deletes chapters and history (NB-011).
        val mangaDir = fileSystem.getMangaDirectory(manga.url)
            ?: throw java.io.IOException("Local manga directory inaccessible: ${manga.url}")
        val chapters = (
            mangaDir.listFiles()?.toList()
                ?: throw java.io.IOException("Local manga directory unreadable: ${manga.url}")
            )
            // Only keep supported formats
            .filterNot { it.name.orEmpty().startsWith('.') }
            .filter { it.isDirectory || Archive.isSupported(it) || it.extension.equals("epub", true) }
            .map { chapterFile ->
                SChapter.create().apply {
                    url = "${manga.url}/${chapterFile.name}"
                    name = if (chapterFile.isDirectory) {
                        chapterFile.name
                    } else {
                        chapterFile.nameWithoutExtension
                    }.orEmpty()
                    date_upload = chapterFile.lastModified()

                    try {
                        val format = Format.valueOf(chapterFile)
                        if (format is Format.Epub) {
                            EpubReader(format.file.archiveReader(context, cbzCrypto::getDecryptedPasswordCbz)).use { epub ->
                                epub.fillMetadata(manga, this)
                            }
                        } else {
                            getComicInfoForChapter(chapterFile) { stream, encrypted ->
                                setChapterDetailsFromComicInfoFile(stream, this)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e) { "Failed to read metadata for ${chapterFile.name}" }
                    }
                }
            }
            .sortedWith { c1, c2 ->
                c2.name.compareToCaseInsensitiveNaturalOrder(c1.name)
            }

        // Copy the cover from the first chapter that yields one (P23-CBZ-08)
        if (manga.thumbnail_url.isNullOrBlank()) {
            for (chapter in chapters.asReversed()) {
                if (updateCover(chapter, manga) != null) break
            }
        }

        chapters
    }

    // Filters
    override fun getFilterList() = FilterList(OrderBy.Popular(context))

    // Unused stuff
    override suspend fun getPageList(chapter: SChapter): List<Page> = throw UnsupportedOperationException("Unused")

    fun getFormat(chapter: SChapter): Format {
        try {
            val (mangaDirName, chapterName) = chapter.url.split('/', limit = 2)
            return fileSystem.getBaseDirectory()
                ?.findFile(mangaDirName)
                ?.findFile(chapterName)
                ?.let(Format.Companion::valueOf)
                ?: throw Exception(context.stringResource(MR.strings.chapter_not_found))
        } catch (e: Format.UnknownFormatException) {
            throw Exception(context.stringResource(MR.strings.local_invalid_format))
        } catch (e: Exception) {
            throw e
        }
    }

    private fun updateCover(chapter: SChapter, manga: SManga): UniFile? {
        return try {
            when (val format = getFormat(chapter)) {
                is Format.Directory -> {
                    val entry = format.file.listFiles()
                        ?.sortedWith { f1, f2 ->
                            f1.name.orEmpty().compareToCaseInsensitiveNaturalOrder(
                                f2.name.orEmpty(),
                            )
                        }
                        ?.find {
                            !it.isDirectory && ImageUtil.isImage(it.name) { it.openInputStream() }
                        }

                    entry?.let { coverManager.update(manga, it.openInputStream()) }
                }
                is Format.Archive -> {
                    format.file.archiveReader(context, cbzCrypto::getDecryptedPasswordCbz).use { reader ->
                        val entry = reader.useEntries { entries ->
                            entries
                                .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
                                .find { it.isFile && ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! } }
                        }

                        entry?.let { coverManager.update(manga, reader.getInputStream(it.name)!!, reader.encrypted) }
                    }
                }
                is Format.Epub -> {
                    EpubReader(format.file.archiveReader(context, cbzCrypto::getDecryptedPasswordCbz)).use { epub ->
                        val entry = epub.getImagesFromPages().firstOrNull()

                        entry?.let { coverManager.update(manga, epub.getInputStream(it)!!) }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e // P26-806
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Error updating cover for ${manga.title}" }
            null
        }
    }

    companion object {
        const val ID = 0L
        const val HELP_URL = "https://mihon.app/docs/guides/local-source/"

        // SY -->
        const val COMIC_INFO_ARCHIVE = "ComicInfo.cbm"

        private const val MAX_LEGACY_DETAILS_BYTES = 1_000_000L
        // SY <--

        private val LATEST_THRESHOLD = 7.days.inWholeMilliseconds
    }
}

fun Manga.isLocal(): Boolean = source == LocalSource.ID

fun Source.isLocal(): Boolean = id == LocalSource.ID

fun DomainSource.isLocal(): Boolean = id == LocalSource.ID
