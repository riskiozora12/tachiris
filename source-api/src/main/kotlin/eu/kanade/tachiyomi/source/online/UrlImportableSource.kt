package eu.kanade.tachiyomi.source.online

import android.net.Uri
import eu.kanade.tachiyomi.source.Source
import java.net.URI
import java.net.URISyntaxException

/**
 * SY-specific file
 */
interface UrlImportableSource : Source {
    val matchingHosts: List<String>

    fun matchesUri(uri: Uri): Boolean {
        return uri.host.orEmpty().lowercase() in matchingHosts
    }

    fun mapUrlToChapterUrl(uri: Uri): String? = null

    suspend fun mapChapterUrlToMangaUrl(uri: Uri): String? = null

    // This method is allowed to block for IO if necessary
    suspend fun mapUrlToMangaUrl(uri: Uri): String?

    fun cleanMangaUrl(url: String): String {
        return try {
            val uri = URI(url)
            var out = uri.rawPath ?: return url
            if (out.isEmpty()) out = "/"
            if (!out.startsWith("/")) out = "/$out"
            if (uri.rawQuery != null) {
                out += "?" + uri.rawQuery
            }
            if (uri.rawFragment != null) {
                out += "#" + uri.rawFragment
            }
            out
        } catch (e: URISyntaxException) {
            url
        }
    }

    fun cleanChapterUrl(url: String): String {
        return try {
            val uri = URI(url)
            var out = uri.rawPath ?: return url
            if (out.isEmpty()) out = "/"
            if (!out.startsWith("/")) out = "/$out"
            if (uri.rawQuery != null) {
                out += "?" + uri.rawQuery
            }
            if (uri.rawFragment != null) {
                out += "#" + uri.rawFragment
            }
            out
        } catch (e: URISyntaxException) {
            url
        }
    }
}
