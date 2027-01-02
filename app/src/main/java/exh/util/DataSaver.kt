package exh.util

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.source.service.SourcePreferences.DataSaver.BANDWIDTH_HERO
import eu.kanade.domain.source.service.SourcePreferences.DataSaver.IMAGOR
import eu.kanade.domain.source.service.SourcePreferences.DataSaver.NONE
import eu.kanade.domain.source.service.SourcePreferences.DataSaver.WSRV_NL
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import okhttp3.Response
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.util.system.RustWave3
import tachiyomi.core.common.util.system.RustWave5
import java.net.URI
import java.net.URLEncoder

/**
 * SY-specific file
 */
internal fun imageExtension(url: String): String =
    RustWave3.imageExtensionOf(url)
        ?: url.substringBefore('?').substringBefore('#').substringAfterLast('/')
            .substringAfterLast('.', "").lowercase()

interface DataSaver {

    fun compress(imageUrl: String): String

    companion object {
        val NoOp = object : DataSaver {
            override fun compress(imageUrl: String): String {
                return imageUrl
            }
        }

        suspend fun HttpSource.getImage(page: Page, existingSize: Long = 0L, dataSaver: DataSaver): Response {
            return withImage(page, existingSize, dataSaver) { response, _ -> response }
        }

        /**
         * Runs [block] on the compressed image response, falling back to the
         * original image when the proxy request fails, answers an error, or
         * [block] fails while consuming the body (E-NEW-001: a truncated
         * proxy body only surfaces while reading, after a successful
         * response). [block] receives whether this is the fallback attempt,
         * so callers can discard partial output from the proxy attempt.
         * A failure on the original image itself propagates.
         */
        suspend fun <T> HttpSource.withImage(
            page: Page,
            existingSize: Long = 0L,
            dataSaver: DataSaver,
            block: suspend (response: Response, isFallback: Boolean) -> T,
        ): T {
            val imageUrl = page.imageUrl ?: return block(getImage(page, existingSize), false)
            val compressedUrl = dataSaver.compress(imageUrl)
            if (compressedUrl == imageUrl) return block(getImage(page, existingSize), false)
            page.imageUrl = compressedUrl
            try {
                // Never resume a partial file through the proxy: the partial
                // bytes may be original (or compressed) and appending the
                // other kind silently corrupts the page. Resume only applies
                // to the direct route above.
                val response = getImage(page, 0L)
                if (response.isSuccessful) return block(response, false)
                response.close()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // The compression proxy fetches the origin without the source's headers or
                // cookies, so hotlink-protected and signed images fail there (wsrv.nl answers
                // 404) while the original loads fine. Data saving must never break reading.
            } finally {
                page.imageUrl = imageUrl
            }
            // From scratch: a partial compressed file must not be resumed with original bytes
            return block(getImage(page, 0L), true)
        }
    }
}

fun DataSaver(source: Source, preferences: SourcePreferences): DataSaver {
    val dataSaver = preferences.dataSaver.get()
    if (dataSaver != NONE && source.id.toString() in preferences.dataSaverExcludedSources.get()) {
        return DataSaver.NoOp
    }
    return when (dataSaver) {
        NONE -> DataSaver.NoOp
        BANDWIDTH_HERO -> BandwidthHeroDataSaver(preferences)
        WSRV_NL -> WsrvNlDataSaver(preferences)
        IMAGOR -> ImagorDataSaver(preferences)
    }
}

private abstract class ProxyDataSaver(preferences: SourcePreferences) : DataSaver {
    protected val ignoreJpg = preferences.dataSaverIgnoreJpeg.get()
    protected val ignoreGif = preferences.dataSaverIgnoreGif.get()

    /** Host of the user's configured proxy server; blank when the saver has none. */
    protected open val serverHost: String = ""

    override fun compress(imageUrl: String): String {
        if (serverHost.isNotBlank() && imageUrl.contains(serverHost)) {
            return imageUrl
        }
        // P26-405: format from the last path segment's extension, never query/host.
        return when (imageExtension(imageUrl)) {
            "jpeg", "jpg" -> if (ignoreJpg) imageUrl else getUrl(imageUrl)
            "gif" -> if (ignoreGif) imageUrl else getUrl(imageUrl)
            else -> getUrl(imageUrl)
        }
    }

    protected abstract fun getUrl(imageUrl: String): String
}

private class BandwidthHeroDataSaver(preferences: SourcePreferences) : ProxyDataSaver(preferences) {
    private val server = normalizeDataSaverServer(preferences.dataSaverServer.get())
    override val serverHost = server

    private val quality = preferences.dataSaverImageQuality.get()
    private val colorBW = preferences.dataSaverColorBW.toIntRepresentation()
    private val jpeg = preferences.dataSaverImageFormatJpeg.get()

    override fun compress(imageUrl: String): String {
        return if (server.isBlank()) imageUrl else super.compress(imageUrl)
    }

    override fun getUrl(imageUrl: String): String {
        return buildString {
            append(server)
            append("/?l=").append(quality)
            append("&bw=").append(colorBW)
            // The proxy outputs WebP unless the jpeg parameter is present
            if (jpeg) append("&jpeg=1")
            append("&url=").append(encodeUrl(imageUrl))
        }
    }

    private fun Preference<Boolean>.toIntRepresentation() = if (get()) "1" else "0"
}

/**
 * Whether [imageUrl] carries parts that must not be handed to a third-party
 * proxy: a query string (signed/tokenised image URLs), userinfo, or a
 * fragment. Unparseable URLs are treated as sensitive.
 */
internal fun hasSensitiveUrlParts(imageUrl: String): Boolean {
    // SY -->
    RustWave5.hasSensitiveUrlParts(imageUrl)?.let { return it }
    // SY <--
    val uri = runCatching { URI(imageUrl) }.getOrNull() ?: return true
    return uri.rawQuery != null || uri.rawUserInfo != null || uri.rawFragment != null
}

private class WsrvNlDataSaver(preferences: SourcePreferences) : ProxyDataSaver(preferences) {
    private val format = preferences.dataSaverImageFormatJpeg.get()
    private val quality = preferences.dataSaverImageQuality.get()
    private val colorBW = preferences.dataSaverColorBW.get()

    override fun compress(imageUrl: String): String {
        // C-01: wsrv.nl is a third party; never send it a signed/tokenised
        // URL. Those load from the origin instead, uncompressed.
        if (hasSensitiveUrlParts(imageUrl)) return imageUrl
        return super.compress(imageUrl)
    }

    override fun getUrl(imageUrl: String): String {
        val animated = imageExtension(imageUrl) in setOf("webp", "gif") // P26-405
        return buildString {
            append("https://wsrv.nl/?url=").append(encodeUrl(imageUrl))
            if (animated) {
                // n=-1 keeps every frame; converting to JPEG drops the animation to one frame
                if (format) {
                    append("&output=jpg&q=").append(quality).append("&n=-1")
                } else {
                    append("&q=").append(quality).append("&n=-1")
                }
            } else {
                append("&output=").append(if (format) "jpg" else "webp")
                append("&q=").append(quality)
            }
            if (colorBW) append("&filt=greyscale")
        }
    }
}

private class ImagorDataSaver(preferences: SourcePreferences) : ProxyDataSaver(preferences) {
    private val server = normalizeDataSaverServer(preferences.dataSaverImagorServer.get())
    override val serverHost = server

    private val format = if (preferences.dataSaverImageFormatJpeg.get()) "jpeg" else "webp"
    private val quality = preferences.dataSaverImageQuality.get()
    private val colorBW = preferences.dataSaverColorBW.get()

    override fun compress(imageUrl: String): String {
        return if (server.isBlank()) imageUrl else super.compress(imageUrl)
    }

    override fun getUrl(imageUrl: String): String {
        // Requires a server running with -imagor-unsafe for unsigned URLs
        val filters = buildString {
            append("filters:format(").append(format).append("):quality(").append(quality).append(")")
            if (colorBW) append(":grayscale()")
        }
        return "$server/unsafe/$filters/${encodeUrl(imageUrl)}"
    }
}

// The proxied URL travels as a query parameter or path segment, so it must not carry raw
// separators of its own. Form encoding also turns spaces into '+', which some servers keep
// literal, so they are percent-encoded instead.
private fun encodeUrl(imageUrl: String): String =
    RustWave3.encodeUrlForm(imageUrl)
        ?: URLEncoder.encode(imageUrl, "UTF-8").replace("+", "%20")

/** RC18-09: trim pasted whitespace; a server without http(s) scheme or with
 * spaces/query is invalid and compress() falls back to the original URL. */
internal fun normalizeDataSaverServer(raw: String): String {
    // SY -->
    RustWave5.normalizeDataSaverServer(raw)?.let { return it }
    // SY <--
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty()) return ""
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return ""
    if (uri.scheme != "http" && uri.scheme != "https") return ""
    if (uri.host.isNullOrBlank() || trimmed.any { it.isWhitespace() }) return ""
    return trimmed
}
