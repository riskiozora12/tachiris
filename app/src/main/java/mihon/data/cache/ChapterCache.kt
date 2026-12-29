package mihon.data.cache

import android.content.Context
import android.text.format.Formatter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.DownloadStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import logcat.LogPriority
import mihon.core.common.cache.TtlDiskCache
import mihon.core.metro.AppCoroutineScope
import okhttp3.Response
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/**
 * The page lists and images of chapters read online.
 *
 * Page lists expire soon, as sources sign or rotate their image URLs. Images last longer.
 */
@Inject
@SingleIn(AppScope::class)
class ChapterCache(
    private val context: Context,
    private val json: Json,
    @AppCoroutineScope scope: CoroutineScope,
) {

    private val root = File(context.cacheDir, "chapter_cache")

    // Out of the cache directory, so the system clearing that leaves the indexes
    private val indexes = File(context.noBackupFilesDir, "chapter_cache")

    private val pageLists = TtlDiskCache(File(root, "pages"), File(indexes, "pages.index"), 1.hours, scope)

    private val images = TtlDiskCache(File(root, "images"), File(indexes, "images.index"), 1.days, scope)

    init {
        scope.launch {
            // warmUp is lazy on first access; cold start pays nothing.
        }
    }

    suspend fun readableSize(): String = Formatter.formatFileSize(context, pageLists.totalSize() + images.totalSize())

    suspend fun getPageList(chapter: Chapter): List<Page>? {
        val input = pageLists.open(chapter.key) ?: return null
        return try {
            json.decodeFromString(withContext(Dispatchers.IO) { input.bufferedReader().use { it.readText() } })
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logcat(LogPriority.WARN, e) { "Failed to read page list from cache" }
            pageLists.remove(chapter.key)
            null
        }
    }

    suspend fun putPageList(chapter: Chapter, pages: List<Page>) {
        try {
            val value = json.encodeToString(pages).toByteArray()
            pageLists.put(chapter.key) { it.write(value) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logcat(LogPriority.WARN, e) { "Failed to put page list to cache" }
        }
    }

    suspend fun isImageInCache(imageUrl: String): Boolean = imageUrl in images

    /**
     * The image's file, or null when it isn't cached.
     */
    suspend fun getImageFile(imageUrl: String): File? = images.get(imageUrl)

    /**
     * Opens the image, or returns null when it isn't cached.
     */
    suspend fun openImage(imageUrl: String): InputStream? = images.open(imageUrl)

    suspend fun removeImage(imageUrl: String) {
        images.remove(imageUrl)
    }

    /**
     * Stores the image [response] holds, and closes it.
     *
     * @param live also receives the bytes as they arrive.
     */
    @Throws(IOException::class)
    suspend fun putImage(imageUrl: String, response: Response, live: DownloadStream? = null): File {
        // SY -->
        // A non-image or truncated body must never enter the cache: it used
        // to be served again on every reopen until the TTL expired (R1-01).
        // Rejecting also evicts any older poisoned entry for this URL.
        try {
            return putImageChecked(imageUrl, response, live)
        } catch (e: IOException) {
            images.remove(imageUrl)
            throw e
        }
        // SY <--
    }

    // SY -->
    @Throws(IOException::class)
    private suspend fun putImageChecked(imageUrl: String, response: Response, live: DownloadStream?): File {
        response.body.use { body ->
            val contentLength = body.contentLength()
            live?.reserve(contentLength)
            val head = ByteArray(16)
            var headSize = 0
            val file = images.put(imageUrl) { out ->
                body.source().use { source ->
                    val buffer = ByteArray(1 shl 16)
                    val head = ByteArray(16)
                    var headSize = 0
                    var checked = false
                    var total = 0L
                    while (true) {
                        val n = source.read(buffer)
                        if (n < 0) break
                        if (headSize < head.size) {
                            val take = minOf(n, head.size - headSize)
                            buffer.copyInto(head, headSize, 0, take)
                            headSize += take
                        }
                        if (!checked && headSize >= 12) {
                            checked = true
                            if (!isImageHeader(head.copyOf(headSize), body.contentType()?.toString())) {
                                throw IOException("Response is not an image")
                            }
                        }
                        out.write(buffer, 0, n)
                        live?.append(buffer, 0, n)
                        total += n
                    }
                    if (!checked && !isImageHeader(head.copyOf(headSize), body.contentType()?.toString())) {
                        throw IOException("Response is not an image")
                    }
                    if (contentLength >= 0 && total != contentLength) {
                        throw IOException("Truncated image: $total of $contentLength bytes")
                    }
                }
            }
            if (!isImageMagic(head, headSize)) {
                // A challenge/error page must not poison the cache for a day.
                images.remove(imageUrl)
                throw IOException("Response is not an image")
            }
            return file
        }
    }
    // SY <--

    private fun isImageMagic(head: ByteArray, size: Int): Boolean {
        if (size < 3) return false
        fun bytes(vararg values: Int) = values.indices.all { head[it] == values[it].toByte() }
        fun ascii(offset: Int, text: String) =
            size >= offset + text.length && text.indices.all { head[offset + it] == text[it].code.toByte() }
        return bytes(0xFF, 0xD8, 0xFF) || // JPEG
            bytes(0x89, 0x50, 0x4E, 0x47) || // PNG
            ascii(0, "GIF8") ||
            (ascii(0, "RIFF") && ascii(8, "WEBP")) ||
            ascii(4, "ftyp") || // AVIF/HEIF/JP2 family
            bytes(0xFF, 0x0A) || // JXL codestream
            ascii(0, "BM")
    }

    /**
     * Removes everything, returning how many entries there were.
     */
    suspend fun clear(): Int = pageLists.clear() + images.clear()

    private val Chapter.key: String
        get() = "$mangaId$url"
}

// SY -->

/**
 * Whether [head] (the first bytes of a body) starts an image the reader can
 * decode. An unknown magic is accepted only when the server claims an image
 * content type and the body does not look like text (an HTML/JSON error
 * page served with a 200).
 */
internal fun isImageHeader(head: ByteArray, contentType: String?): Boolean {
    if (head.isEmpty()) return false
    fun startsWith(vararg bytes: Int): Boolean =
        head.size >= bytes.size && bytes.indices.all { head[it] == bytes[it].toByte() }
    fun ascii(offset: Int, text: String): Boolean =
        head.size >= offset + text.length &&
            text.indices.all { head[offset + it] == text[it].code.toByte() }

    val knownMagic = startsWith(0xFF, 0xD8, 0xFF) || // JPEG
        startsWith(0x89, 0x50, 0x4E, 0x47) || // PNG
        ascii(0, "GIF8") ||
        (ascii(0, "RIFF") && ascii(8, "WEBP")) ||
        ascii(0, "BM") || // BMP
        startsWith(0xFF, 0x0A) || // JPEG XL
        ascii(0, "qoif") ||
        startsWith(0x49, 0x49, 0x2A, 0x00) || startsWith(0x4D, 0x4D, 0x00, 0x2A) || // TIFF
        (ascii(4, "ftyp") && head.size >= 12 && String(head, 8, 4, Charsets.US_ASCII) in FTYP_IMAGE_BRANDS)
    if (knownMagic) return true

    val first = head.first().toInt().toChar()
    if (first == '<' || first == '{' || first == '[') return false
    return contentType?.substringBefore(';')?.trim()?.startsWith("image/") == true
}

private val FTYP_IMAGE_BRANDS = setOf(
    "avif", "avis", "heic", "heix", "hevc", "hevx", "mif1", "mif2", "msf1", "jxl ",
)
// SY <--
