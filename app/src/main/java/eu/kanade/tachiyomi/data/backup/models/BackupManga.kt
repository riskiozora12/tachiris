package eu.kanade.tachiyomi.data.backup.models

import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import mihon.core.common.extensions.JsonObjectEmptyBytes
import mihon.core.common.extensions.toInstantOrNull
import mihon.core.common.extensions.toJsonObject
import tachiyomi.domain.manga.model.ContentRating
import tachiyomi.domain.manga.model.ExternalLink
import tachiyomi.domain.manga.model.ExtraInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRating
import tachiyomi.domain.manga.model.MangaStats
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.model.MangaTracker
import tachiyomi.domain.manga.model.PreferredReadingMode

@Suppress("DEPRECATION")
@Serializable
class BackupManga(
    // in 1.x some of these values have different names
    // SY -->
    @EncodeDefault
    @ProtoNumber(1) var source: Long = 0,
    // url is called key in 1.x
    @EncodeDefault
    @ProtoNumber(2) var url: String = "",
    // SY <--
    @ProtoNumber(3) var title: String = "",
    @ProtoNumber(4) var artist: String? = null,
    @ProtoNumber(5) var author: String? = null,
    @ProtoNumber(6) var description: String? = null,
    @ProtoNumber(7) var genre: List<String> = emptyList(),
    @ProtoNumber(8) var status: Int = 0,
    // thumbnailUrl is called cover in 1.x
    @ProtoNumber(9) var thumbnailUrl: String? = null,
    // @ProtoNumber(10) val customCover: String = "", 1.x value, not used in 0.x
    // @ProtoNumber(11) val lastUpdate: Long = 0, 1.x value, not used in 0.x
    // @ProtoNumber(12) val lastInit: Long = 0, 1.x value, not used in 0.x
    @ProtoNumber(13) var dateAdded: Long = 0,
    @ProtoNumber(14) var viewer: Int = 0, // Replaced by viewer_flags
    // @ProtoNumber(15) val flags: Int = 0, 1.x value, not used in 0.x
    @ProtoNumber(16) var chapters: List<BackupChapter> = emptyList(),
    @ProtoNumber(17) var categories: List<Long> = emptyList(),
    @ProtoNumber(18) var tracking: List<BackupTracking> = emptyList(),
    // Bump by 100 for values that are not saved/implemented in 1.x but are used in 0.x
    @ProtoNumber(100) var favorite: Boolean = true,
    @ProtoNumber(101) var chapterFlags: Int = 0,
    // @ProtoNumber(102) var brokenHistory, legacy history model with non-compliant proto number
    @ProtoNumber(103) var viewer_flags: Int? = null,
    @ProtoNumber(104) var history: List<BackupHistory> = emptyList(),
    @ProtoNumber(105) var updateStrategy: UpdateStrategy = UpdateStrategy.ALWAYS_UPDATE,
    // SY -->
    @ProtoNumber(106) var lastModifiedAt: Long = 0,
    // SY <--
    @ProtoNumber(107) var favoriteModifiedAt: Long? = null,
    // Mihon values start here
    @ProtoNumber(108) var excludedScanlators: List<String> = emptyList(),
    // SY -->
    @ProtoNumber(109) var version: Long = 0,
    // SY <--
    @ProtoNumber(110) var notes: String = "",
    @ProtoNumber(111) var initialized: Boolean = false,
    @ProtoNumber(112) var memo: ByteArray = JsonObjectEmptyBytes,
    @ProtoNumber(113) var nextUpdate: Long = 0,
    @ProtoNumber(114) var altTitles: List<String> = emptyList(),
    @ProtoNumber(115) var banner: String? = null,
    @ProtoNumber(116) var language: String? = null,
    @ProtoNumber(117) var contentRating: Int? = null,
    @ProtoNumber(118) var score: Int? = null,
    @ProtoNumber(119) var readingMode: Int? = null,
    @ProtoNumber(120) var votes: Int? = null,
    @ProtoNumber(121) var originalLanguage: String? = null,
    @ProtoNumber(122) var externalLinks: List<BackupExternalLink> = emptyList(),
    @ProtoNumber(123) var trackers: Map<String, String> = emptyMap(),
    @ProtoNumber(124) var views: Long? = null,
    @ProtoNumber(125) var likes: Long? = null,
    @ProtoNumber(126) var followers: Long? = null,
    @ProtoNumber(127) var extraInfo: List<BackupExtraInfo> = emptyList(),

    // SY -->
    // SY specific values
    @ProtoNumber(600) var mergedEntries: List<BackupMergedEntry> = emptyList(),
    @ProtoNumber(601) var flatMetadata: BackupFlatMetadata? = null,
    @ProtoNumber(602) var customStatus: Int = 0,
    @ProtoNumber(603) var customThumbnailUrl: String? = null,
    @ProtoNumber(604) var mergeSettings: BackupMergeSettings? = null,

    // J2K specific values
    @ProtoNumber(800) var customTitle: String? = null,
    @ProtoNumber(801) var customArtist: String? = null,
    @ProtoNumber(802) var customAuthor: String? = null,
    // skipping 803 due to using duplicate value in previous builds
    @ProtoNumber(804) var customDescription: String? = null,
    @ProtoNumber(805) var customGenre: List<String>? = null,
    // SY <--

) {
    fun getMangaImpl(): Manga {
        return Manga.create().copy(
            url = this@BackupManga.url,
            // SY -->
            ogTitle = this@BackupManga.title,
            ogArtist = this@BackupManga.artist,
            ogAuthor = this@BackupManga.author,
            ogThumbnailUrl = this@BackupManga.thumbnailUrl,
            ogDescription = this@BackupManga.description,
            ogGenre = this@BackupManga.genre,
            ogStatus = this@BackupManga.status.toLong(),
            // SY <--
            altTitles = this@BackupManga.altTitles,
            banner = this@BackupManga.banner,
            language = this@BackupManga.language,
            contentRating = this@BackupManga.contentRating?.let(ContentRating::fromCode),
            rating = this@BackupManga.score?.let {
                MangaRating(it.coerceIn(0, 100), this@BackupManga.votes?.takeIf { votes -> votes >= 0 })
            },
            preferredReadingMode = this@BackupManga.readingMode?.let(PreferredReadingMode::fromCode),
            originalLanguage = this@BackupManga.originalLanguage?.lowercase(),
            externalLinks = this@BackupManga.externalLinks.map {
                ExternalLink(it.label, it.url, it.language?.lowercase())
            },
            extraInfo = this@BackupManga.extraInfo.map { ExtraInfo(it.label, it.value) },
            trackers = this@BackupManga.trackers
                .mapNotNull { (key, id) -> MangaTracker.fromKey(key)?.let { it to id } }
                .toMap(),
            stats = MangaStats(
                views = this@BackupManga.views?.takeIf { it >= 0 },
                likes = this@BackupManga.likes?.takeIf { it >= 0 },
                followers = this@BackupManga.followers?.takeIf { it >= 0 },
            ),
            source = this@BackupManga.source,
            // For libraries older than dateAdded, the favorite timestamp is the only record of when
            // an entry was added. It was written by a trigger in seconds, unlike dateAdded.
            favoriteAt = if (this@BackupManga.favorite) {
                this@BackupManga.dateAdded.toInstantOrNull()
                    ?: this@BackupManga.favoriteModifiedAt?.toInstantOrNull()
                    ?: Manga.UNKNOWN_FAVORITE_AT
            } else {
                null
            },
            viewerFlags = (this@BackupManga.viewer_flags ?: this@BackupManga.viewer).toLong(),
            chapterFlags = this@BackupManga.chapterFlags.toLong(),
            updateStrategy = this@BackupManga.updateStrategy,
            notes = this@BackupManga.notes,
            initialized = this@BackupManga.initialized,
            memo = this@BackupManga.memo.toJsonObject(),
            nextUpdate = this@BackupManga.nextUpdate.toInstantOrNull(),
            // SY -->
            lastModifiedAt = this@BackupManga.lastModifiedAt,
            version = this@BackupManga.version,
            userTitle = this@BackupManga.customTitle,
            userAuthor = this@BackupManga.customAuthor,
            userArtist = this@BackupManga.customArtist,
            userThumbnailUrl = this@BackupManga.customThumbnailUrl,
            userDescription = this@BackupManga.customDescription,
            userGenre = this@BackupManga.customGenre,
            userStatus = this@BackupManga.customStatus.takeUnless { it == 0 }?.toLong(),
            // SY <--
        )
    }
}
