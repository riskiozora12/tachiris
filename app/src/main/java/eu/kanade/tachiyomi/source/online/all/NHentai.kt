package eu.kanade.tachiyomi.source.online.all

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.newCachelessCallWithProgress
import eu.kanade.tachiyomi.source.PagePreviewInfo
import eu.kanade.tachiyomi.source.PagePreviewPage
import eu.kanade.tachiyomi.source.PagePreviewSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.MetadataSource
import eu.kanade.tachiyomi.source.online.NamespaceSource
import eu.kanade.tachiyomi.source.online.UrlImportableSource
import exh.GalleryAdder
import exh.metadata.metadata.NHentaiSearchMetadata
import exh.metadata.metadata.RaisedSearchMetadata
import exh.metadata.metadata.base.RaisedTag
import exh.source.DelegatedHttpSource
import exh.util.trimOrNull
import exh.util.urlImportFetchSearchManga
import exh.util.urlImportFetchSearchMangaSuspend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.CacheControl
import okhttp3.Response
import rx.Observable
import tachiyomi.core.common.util.lang.runAsObservable

/**
 * SY-specific file
 */
@AssistedInject
class NHentai(
    @Assisted delegate: HttpSource,
    val context: Context,
    private val galleryAdder: GalleryAdder,
) :
    DelegatedHttpSource(delegate),
    MetadataSource<NHentaiSearchMetadata, Response>,
    UrlImportableSource,
    NamespaceSource,
    PagePreviewSource {
    @AssistedFactory
    fun interface Factory {
        fun create(delegate: HttpSource): NHentai
    }

    override val metaClass = NHentaiSearchMetadata::class
    override fun newMetaInstance() = NHentaiSearchMetadata()

    private val sourcePreferences: SharedPreferences by lazy {
        context.getSharedPreferences("source_$id", 0x0000)
    }

    private val preferredTitle: Int
        get() = when (sourcePreferences.getString(TITLE_PREF, "full")) {
            "full" -> NHentaiSearchMetadata.TITLE_TYPE_ENGLISH
            else -> NHentaiSearchMetadata.TITLE_TYPE_SHORT
        }

    // Support direct URL importing
    @Deprecated("Use the non-RxJava API instead", replaceWith = ReplaceWith("getSearchManga"))
    override fun fetchSearchManga(page: Int, query: String, filters: FilterList) =
        urlImportFetchSearchManga(context, galleryAdder, query) {
            @Suppress("DEPRECATION")
            super<DelegatedHttpSource>.fetchSearchManga(page, query, filters)
        }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
        return urlImportFetchSearchMangaSuspend(context, galleryAdder, query) {
            super<DelegatedHttpSource>.getSearchManga(page, query, filters)
        }
    }

    override val overridesMangaDetails = true

    @Deprecated("Use the 1.x API instead", replaceWith = ReplaceWith("getMangaDetails"))
    override fun fetchMangaDetails(manga: SManga): Observable<SManga> {
        return runAsObservable {
            val response = client.newCall(mangaDetailsRequest(manga)).awaitSuccess()
            parseToManga(manga, response)
        }
    }

    override suspend fun parseIntoMetadata(metadata: NHentaiSearchMetadata, input: Response) {
        ensureNhConfig()
        val jsonResponse = jsonParser.decodeFromString<JsonResponse>(input.body.string())

        with(metadata) {
            nhId = jsonResponse.id

            uploadDate = jsonResponse.uploadDate

            favoritesCount = jsonResponse.numFavorites

            mediaId = jsonResponse.mediaId

            jsonResponse.title?.let { title ->
                japaneseTitle = title.japanese
                shortTitle = title.pretty
                englishTitle = title.english
            }

            preferredTitle = this@NHentai.preferredTitle

            coverImageUrl =
                jsonResponse.cover?.path?.let { "$thumbServer/$it" }
                    ?: jsonResponse.thumbnail?.path?.let { "$thumbServer/$it" }

            pageImagePreviewUrls = jsonResponse.pages.mapNotNull { it.thumbnail }

            scanlator = jsonResponse.scanlator?.trimOrNull()

            tags.clear()
            jsonResponse.tags.filter {
                it.type != null && it.name != null
            }.mapTo(tags) {
                RaisedTag(
                    it.type!!,
                    it.name!!,
                    if (it.type == NHentaiSearchMetadata.NHENTAI_CATEGORIES_NAMESPACE) {
                        RaisedSearchMetadata.TAG_TYPE_VIRTUAL
                    } else {
                        NHentaiSearchMetadata.TAG_TYPE_DEFAULT
                    },
                )
            }
        }
    }

    @Serializable
    data class JsonConfig(
        @SerialName("image_servers")
        val imageServers: List<String> = emptyList(),
        @SerialName("thumb_servers")
        val thumbServers: List<String> = emptyList(),
    )

    @Serializable
    data class JsonResponse(
        val id: Long,
        @SerialName("media_id")
        val mediaId: String? = null,
        val title: JsonTitle? = null,
        val cover: JsonPage? = null,
        val thumbnail: JsonPage? = null,
        val scanlator: String? = null,
        @SerialName("upload_date")
        val uploadDate: Long? = null,
        val tags: List<JsonTag> = emptyList(),
        @SerialName("num_pages")
        val numPages: Int? = null,
        @SerialName("num_favorites")
        val numFavorites: Long? = null,
        val pages: List<JsonPage> = emptyList(),
    )

    @Serializable
    data class JsonTitle(
        val english: String? = null,
        val japanese: String? = null,
        val pretty: String? = null,
    )

    @Serializable
    data class JsonPage(
        val path: String? = null,
        val width: Long? = null,
        val height: Long? = null,
        val thumbnail: String? = null,
    )

    @Serializable
    data class JsonTag(
        val id: Long? = null,
        val type: String? = null,
        val name: String? = null,
        val url: String? = null,
        val count: Long? = null,
    )

    override val matchingHosts = listOf(
        "nhentai.net",
    )

    override suspend fun mapUrlToMangaUrl(uri: Uri): String? {
        if (uri.pathSegments.firstOrNull()?.lowercase() != "g") {
            return null
        }

        // P19-302: decoded segments can smuggle '/'/'?'/'#'; gallery ids are numeric.
        val id = uri.pathSegments.getOrNull(1)?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?: return null
        return "$baseUrl/g/$id/"
    }

    override suspend fun getPagePreviewList(manga: SManga, chapters: List<SChapter>, page: Int): PagePreviewPage {
        ensureNhConfig()
        // One host for the whole list: the list is cached for an hour, and
        // spreading it over hosts pins a quarter of it to a dead host.
        val host = thumbServer
        val metadata = fetchOrLoadMetadata(manga) {
            client.newCall(mangaDetailsRequest(manga)).awaitSuccess()
        }
        return PagePreviewPage(
            page,
            metadata.pageImagePreviewUrls.mapIndexed { index, path ->
                PagePreviewInfo(
                    index + 1,
                    imageUrl = "$host/$path",
                    cacheKey = "https://nhentai.net/$path",
                )
            },
            false,
            1,
        )
    }

    var nhConfig: JsonConfig? = null
    private var nhConfigFetchedAt: Long = 0

    suspend fun ensureNhConfig() {
        val fresh = nhConfig != null &&
            System.currentTimeMillis() - nhConfigFetchedAt < NH_CONFIG_TTL_MS
        if (!fresh) getNhConfig()
    }

    suspend fun getNhConfig() {
        try {
            val response =
                withContext(Dispatchers.IO) { client.newCall(GET("https://nhentai.net/api/v2/config", headers)).awaitSuccess() }
            val body = response.body.string()
            val decoded = jsonParser.decodeFromString<JsonConfig>(body)
            // An empty server list would crash every preview; treat it as a
            // failed fetch and keep the fallback only until the next retry.
            check(decoded.thumbServers.isNotEmpty() && decoded.imageServers.isNotEmpty())
            nhConfig = decoded
            nhConfigFetchedAt = System.currentTimeMillis()
        } catch (_: Exception) {
            nhConfig = JsonConfig(
                (1..4).map { n -> "https://i$n.nhentai.net" },
                (1..4).map { n -> "https://t$n.nhentai.net" },
            )
            // Retry soon instead of pinning the fallback for the process.
            nhConfigFetchedAt = System.currentTimeMillis() - NH_CONFIG_TTL_MS + NH_CONFIG_RETRY_MS
        }
    }

    val thumbServer: String
        get() = nhConfig?.thumbServers?.randomOrNull() ?: "https://t1.nhentai.net"

    override suspend fun fetchPreviewImage(page: PagePreviewInfo, cacheControl: CacheControl?): Response {
        // The same path is served by every thumb host; if the host pinned
        // in the cached preview list is dead, try the others.
        val path = page.imageUrl.substringAfter(".nhentai.net/", "")
        val hosts = (nhConfig?.thumbServers.orEmpty() + (1..4).map { "https://t$it.nhentai.net" })
            .distinct()
        var lastFailure: Exception? = null
        for (host in hosts) {
            val url = if (path.isEmpty()) page.imageUrl else "$host/$path"
            try {
                return client.newCachelessCallWithProgress(
                    if (cacheControl != null) GET(url, cache = cacheControl) else GET(url),
                    page,
                ).awaitSuccess()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                lastFailure = e
                if (path.isEmpty()) break
            }
        }
        throw lastFailure ?: IllegalStateException("No thumbnail host available")
    }

    companion object {
        const val otherId = 7309872737163460316L

        val NHENTAI_SOURCE_IDS = listOf(
            7309872737163460316L, // all
            3122156392225024195L, // en
            4726175775739752699L, // ja
            2203215402871965477L, // zh
        )

        private val jsonParser = Json {
            ignoreUnknownKeys = true
        }
        private const val NH_CONFIG_TTL_MS = 60 * 60 * 1000L
        private const val NH_CONFIG_RETRY_MS = 5 * 60 * 1000L
        private const val TITLE_PREF = "Display manga title as:"
    }
}
