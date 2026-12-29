package eu.kanade.domain.manga.model

import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import mihon.domain.manga.model.toDomain
import mihon.domain.manga.model.toSManga
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.core.metadata.comicinfo.ComicInfoPublishingStatus
import tachiyomi.core.metadata.comicinfo.toComicInfoManga
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaStats

// TODO: move these into the domain model
val Manga.readingMode: Long
    get() = viewerFlags and ReadingMode.MASK.toLong()

val Manga.readerOrientation: Long
    get() = viewerFlags and ReaderOrientation.MASK.toLong()

fun Manga.downloadedFilter(downloadedOnly: Boolean): TriState {
    if (downloadedOnly) return TriState.ENABLED_IS
    return when (downloadedFilterRaw) {
        Manga.CHAPTER_SHOW_DOWNLOADED -> TriState.ENABLED_IS
        Manga.CHAPTER_SHOW_NOT_DOWNLOADED -> TriState.ENABLED_NOT
        else -> TriState.DISABLED
    }
}

fun Manga.chaptersFiltered(downloadedOnly: Boolean): Boolean {
    return unreadFilter != TriState.DISABLED ||
        downloadedFilter(downloadedOnly) != TriState.DISABLED ||
        bookmarkedFilter != TriState.DISABLED
}

fun Manga.toSManga(): SManga = SManga.create().also {
    it.url = url
    // SY -->
    it.title = ogTitle
    it.artist = ogArtist
    it.author = ogAuthor
    it.description = ogDescription
    it.genres = ogGenre.orEmpty()
    it.status = ogStatus.toInt()
    // SY <--
    it.altTitles = altTitles
    it.thumbnail_url = thumbnailUrl
    it.banner = banner
    it.language = language
    it.contentRating = contentRating?.toSManga()
    it.rating = rating?.toSManga()
    it.originalLanguage = originalLanguage
    it.externalLinks = externalLinks.toSManga()
    it.extraInfo = extraInfo.toSManga()
    it.trackers = trackers.toSManga()
    it.stats = stats.toSManga()
    it.readingMode = preferredReadingMode?.toSManga()
    it.update_strategy = updateStrategy
    it.initialized = initialized
    it.memo = memo
}

// SY -->
fun Manga.copyFrom(other: SManga): Manga {
    val author = other.author ?: ogAuthor
    val artist = other.artist ?: ogArtist
    val thumbnailUrl = other.thumbnail_url ?: ogThumbnailUrl
    val description = other.description ?: ogDescription
    val genres = other.getGenresOrNull() ?: ogGenre
    return this.copy(
        ogAuthor = author,
        ogArtist = artist,
        ogThumbnailUrl = thumbnailUrl,
        ogDescription = description,
        ogGenre = genres,
        ogStatus = other.status.toLong(),
        altTitles = other.altTitles.ifEmpty { altTitles },
        banner = other.banner ?: banner,
        language = other.language?.ifEmpty { null }?.lowercase() ?: language,
        originalLanguage = other.originalLanguage?.ifEmpty { null }?.lowercase() ?: originalLanguage,
        contentRating = other.contentRating?.toDomain() ?: contentRating,
        rating = other.rating?.toDomain() ?: rating,
        preferredReadingMode = other.readingMode?.toDomain() ?: preferredReadingMode,
        externalLinks = other.externalLinks.toDomain().ifEmpty { externalLinks },
        extraInfo = other.extraInfo.toDomain().ifEmpty { extraInfo },
        trackers = other.trackers.toDomain().ifEmpty { trackers },
        stats = other.stats.toDomain().takeIf { it != MangaStats() } ?: stats,
        updateStrategy = other.update_strategy,
        initialized = other.initialized && initialized,
        memo = other.memo,
    )
}
// SY <--

fun Manga.hasCustomCover(coverCache: CoverCache): Boolean {
    return coverCache.hasCustomCover(id)
}

// SY -->
fun Manga.hasCustomInfo(): Boolean {
    return userTitle != null ||
        userAuthor != null ||
        userArtist != null ||
        userThumbnailUrl != null ||
        userDescription != null ||
        userGenre != null ||
        userStatus != null
}
// SY <--

/**
 * Creates a ComicInfo instance based on the manga and chapter metadata.
 */
fun getComicInfo(
    manga: Manga,
    chapter: Chapter,
    urls: List<String>,
    categories: List<String>?,
    sourceName: String,
    // SY -->
    comicInfoPadding: String?,
    // SY <--
): ComicInfo {
    val date = chapter.dateUpload?.toLocalDateTime(TimeZone.currentSystemDefault())

    return ComicInfo(
        title = ComicInfo.Title(chapter.name),
        series = ComicInfo.Series(manga.title),
        number = chapter.number?.takeIf { chapter.isRecognizedNumber }?.let { ComicInfo.Number(it) },
        volume = chapter.volume?.takeIf { it.toDoubleOrNull() != null }?.let { ComicInfo.Volume(it) },
        web = ComicInfo.Web(urls.joinToString(" ")),
        languageISO = chapter.language?.let { ComicInfo.LanguageISO(it) },
        manga = manga.preferredReadingMode?.toSManga()?.toComicInfoManga(),
        summary = manga.description?.let { ComicInfo.Summary(it) },
        writer = manga.author?.let { ComicInfo.Writer(it) },
        penciller = manga.artist?.let { ComicInfo.Penciller(it) },
        translator = chapter.scanlators.joinToString().ifEmpty { null }?.let { ComicInfo.Translator(it) },
        genre = manga.genre?.let { ComicInfo.Genre(it.joinToString()) },
        publishingStatus = ComicInfo.PublishingStatusTachiyomi(
            ComicInfoPublishingStatus.toComicInfoValue(manga.status.code.toLong()),
        ),
        categories = categories?.let { ComicInfo.CategoriesTachiyomi(it.joinToString()) },
        source = ComicInfo.SourceMihon(sourceName),
        // SY -->
        padding = comicInfoPadding?.let { ComicInfo.PaddingTachiyomiSY(it) },
        // SY <--
        inker = null,
        colorist = null,
        letterer = null,
        coverArtist = null,
        tags = null,
        year = date?.year?.let { ComicInfo.Year(it) },
        month = date?.month?.number?.let { ComicInfo.Month(it) },
        day = date?.day?.let { ComicInfo.Day(it) },
    )
}
