package eu.kanade.tachiyomi.data.coil

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.core.graphics.createBitmap
import ca.mpreg.imagedecoder.ImageDecoder
import coil3.Canvas
import coil3.Image
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.DecodeUtils
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.allowRgb565
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.util.storage.CbzCrypto
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import mihon.core.archive.ArchiveReader
import mihon.core.archive.archiveReader
import okio.BufferedSource
import rustanything.TachirisRsNative
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.RustNative
import java.io.BufferedInputStream
import kotlin.math.min
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * A [Decoder] that uses [ImageDecoder] to decode image formats not supported
 * by the Android system decoder (AVIF, JXL, HEIF, etc.).
 */
class ImageDecoder(
    private val resources: ImageSource,
    private val options: Options,
    // SY -->
    private val cbzCrypto: CbzCrypto,
    // SY <--
) : Decoder {

    /**
     * Wraps a raw [ImageDecoder.Frame] as a Coil [Image] for callers that want
     * direct access to the RGBA [java.nio.ByteBuffer] (e.g. the new-decoder path).
     */
    class DecodeResultImage(
        val frame: ImageDecoder.Frame,
        val isHdr: Boolean,
        val hdrHeadroom: Float,
        val gainmap: ImageDecoder.Gainmap?,
        val isAnimated: Boolean = false,
    ) : Image {
        val image: java.nio.ByteBuffer get() = frame.image

        // Taken now: a caller may close the frame once it has the pixels.
        override val size: Long = frame.image.capacity().toLong()
        override val width: Int get() = frame.width
        override val height: Int get() = frame.height
        override val shareable: Boolean get() = true
        override fun draw(canvas: Canvas) {}
    }

    /**
     * A page cut into immutable strips of about [STRIP_BYTES] each. The renderer uploads an
     * immutable bitmap only when it is drawn, so only the strips on screen reach the GPU instead of
     * the whole page as one texture.
     */
    class StripsImage(val strips: List<Bitmap>) : Image {
        override val size: Long = strips.sumOf { it.allocationByteCount.toLong() }
        override val width: Int = strips.firstOrNull()?.width ?: 0
        override val height: Int = strips.sumOf { it.height }
        override val shareable: Boolean get() = false
        override fun draw(canvas: Canvas) {}
    }

    override suspend fun decode(): DecodeResult {
        if (options.webtoonStrips) return decodeStrips()

        // SY -->
        var coverStream: BufferedInputStream? = null
        if (resources.source().peek().use { cbzCrypto.detectCoverImageArchive(it.inputStream()) }) {
            if (resources.source().peek().use { ImageUtil.findImageType(it.inputStream()) == null }) {
                // D-RC18-4: network sources are not file-backed; fall through.
                coverStream = runCatching { resources.file().toFile() }.getOrNull()
                    ?.let { UniFile.fromFile(it) }
                    ?.archiveReader(context = options.context, cbzCrypto::getDecryptedPasswordCbz)
                    ?.getCoverStream()
            }
        }
        // SY <--

        return resources.source().use {
            /* SY --> */ coverStream.use { coverStream ->
                /* SY <-- */
                ImageDecoder.open(/* SY --> */ coverStream ?: /* SY <-- */ it.inputStream()).use { dec ->
                    // Raw frame for custom rendering; sampling is the caller's.
                    if (options.newDecoder) {
                        return@use DecodeResult(
                            image = DecodeResultImage(
                                dec.decodeNext(),
                                dec.isHdr,
                                dec.hdrHeadroom,
                                if (dec.hdrKind == ImageDecoder.HdrKind.GAINMAP) dec.getGainmap() else null,
                                isAnimated = dec.hasNext,
                            ),
                            isSampled = false,
                        )
                    }

                    // Shrunk while decoding. Sizes round up, so may be a pixel over BitmapFactory's.
                    val sampleSize = DecodeUtils.calculateInSampleSize(
                        srcWidth = dec.width,
                        srcHeight = dec.height,
                        dstWidth = options.size.widthPx(options.scale) { dec.width },
                        dstHeight = options.size.heightPx(options.scale) { dec.height },
                        scale = options.scale,
                    )
                    val bitmap = dec.decodeToBitmap(null, sampleSize)
                    // P26-404: honour allowRgb565 (low-RAM) for opaque non-HDR covers.
                    val finalBitmap = if (options.allowRgb565 && !dec.isHdr && !bitmap.hasAlpha() &&
                        bitmap.config != Bitmap.Config.RGB_565
                    ) {
                        bitmap.copy(Bitmap.Config.RGB_565, false).also { bitmap.recycle() }
                    } else {
                        bitmap
                    }
                    DecodeResult(
                        image = finalBitmap.asImage(),
                        isSampled = sampleSize > 1,
                    )
                }
            }
        }
    }

    /**
     * Copies bands of rows straight from the native frame into strips, so the page never exists as
     * one Java bitmap on top of the frame. The frame is decoded once, at the largest whole fraction
     * still at least the strip width: per-strip regions would re-decode the rows above each.
     *
     * Strips keep the resolution a power-of-two sample size leaves, like the other paths, so zooming
     * in still shows the page's detail, unless that would make the page take more than
     * [MAX_PAGE_BYTES]. They are never narrower than the view, so the page stays sharp unzoomed.
     */
    private suspend fun decodeStrips(): DecodeResult = stripDecodes.withPermit {
        val (frame, isHdr, widths) = resources.source().use {
            ImageDecoder.open(it.inputStream()).use { dec ->
                val bytesPerPixel = if (dec.isHdr) 8 else 4
                val viewWidth = options.size.widthPx(options.scale) { dec.width }
                val sampleSize = DecodeUtils.calculateInSampleSize(
                    srcWidth = dec.width,
                    srcHeight = dec.height,
                    dstWidth = viewWidth,
                    dstHeight = options.size.heightPx(options.scale) { dec.height },
                    scale = options.scale,
                )
                // SY -->
                // Low-RAM profile: a smaller page budget on top of the
                // RGB565 strips below, so a tall webtoon page cannot claim
                // the full budget on a device that is already short on RAM.
                val maxPageBytes = if (options.readerLowRam) LOW_RAM_MAX_PAGE_BYTES else MAX_PAGE_BYTES
                // SY <--
                val budgetWidth = sqrt(maxPageBytes.toDouble() / bytesPerPixel * dec.width / dec.height).toInt()
                val stripWidth = min(
                    maxOf(viewWidth, min(dec.width / sampleSize, budgetWidth)),
                    (budgetWidth * 3 / 2).coerceAtLeast(1),
                )
                    // Older GPUs can't draw a texture wider than this
                    .coerceAtMost(MAX_STRIP_WIDTH)
                    .coerceIn(1, dec.width)
                // Floor division let the decoded frame reach ~2x stripWidth
                // per axis, blowing the page byte budget up to ~4x. Ceil
                // keeps the frame inside the budget; strips may sit slightly
                // under view width and upscale a little.
                val byWidth = (dec.width + stripWidth - 1) / stripWidth
                val byBudget = ceil(
                    sqrt(dec.width.toDouble() * dec.height * bytesPerPixel / maxPageBytes),
                ).toInt()
                val decodeSample = maxOf(byWidth, byBudget).coerceAtLeast(1)
                val effectiveStripWidth = min(stripWidth, (dec.width + decodeSample - 1) / decodeSample)
                Triple(dec.decode(null, decodeSample), dec.isHdr, effectiveStripWidth to dec.width)
            }
        }
        val (stripWidth, pageWidth) = widths
        frame.use {
            // SY -->
            // Rust slicing (rust/tachiris): one pass over the frame's native
            // memory, one immutable Bitmap per strip. The Kotlin path below
            // still handles HDR frames and library-less builds.
            if (!isHdr) {
                decodeStripsNative(frame, stripWidth, /* SY --> */ options.readerLowRam /* SY <-- */)?.let { strips ->
                    val result = if (options.cropBorders) trimStripBorders(strips) else strips
                    return@use DecodeResult(image = StripsImage(result), isSampled = stripWidth < pageWidth)
                }
            }
            // SY <--
            val config = if (isHdr) Bitmap.Config.RGBA_F16 else Bitmap.Config.ARGB_8888
            val bytesPerPixel = if (isHdr) 8 else 4
            val rowBytes = frame.width * bytesPerPixel
            val scale = stripWidth.toFloat() / frame.width

            // Strips of about the same size in bytes, so each takes about as long to upload
            // SY -->
            val stripBytes = if (options.readerLowRam) LOW_RAM_STRIP_BYTES else STRIP_BYTES
            // SY <--
            val stripRows = (stripBytes / (stripWidth * bytesPerPixel)).coerceAtLeast(1)
            val bandRows = (stripRows / scale).toInt().coerceIn(1, frame.height)
            val matrix = Matrix().apply { setScale(scale, scale) }
            val band = createBitmap(frame.width, bandRows, config)
            val strips = (0..<frame.height step bandRows).map { top ->
                val rows = min(bandRows, frame.height - top)
                if (rows != band.height) band.reconfigure(frame.width, rows, config)
                band.copyPixelsFromBuffer(
                    frame.image.duplicate().apply {
                        position(top * rowBytes)
                        limit((top + rows) * rowBytes)
                    },
                )
                val strip = if (stripWidth < frame.width) {
                    Bitmap.createBitmap(band, 0, 0, frame.width, rows, matrix, true)
                } else {
                    band
                }
                // createBitmap returns a mutable bitmap despite its docs, and copy is the only way to an immutable one
                val immutable = strip.copy(config, false).also { if (strip !== band) strip.recycle() }
                // SY -->
                // Low-RAM profile: keep strips as RGB565 (half the bytes).
                // Pages with real transparency stay ARGB, RGB565 has no alpha.
                if (options.readerLowRam && !isHdr && !immutable.hasAlpha()) {
                    immutable.copy(Bitmap.Config.RGB_565, false).also { immutable.recycle() }
                } else {
                    immutable
                }
                // SY <--
            }
            band.recycle()
            DecodeResult(image = StripsImage(strips), isSampled = stripWidth < pageWidth)
        }
    }

    // SY -->

    /**
     * The Rust strip session for an RGBA frame: `begin` plans the layout over the frame's native
     * buffer, `next` hands out one strip's pixels at a time and `end` releases the plan, so peak
     * memory stays at a single strip instead of a scaled copy of the page.
     */
    private fun decodeStripsNative(
        frame: ImageDecoder.Frame,
        stripWidth: Int,
        // SY -->
        lowRam: Boolean = false,
        // SY <--
    ): List<Bitmap>? {
        val buffer = frame.image
        if (!buffer.isDirect) return null
        val handle = RustNative.bridge { slot ->
            TachirisRsNative.n_beginStrips(buffer, frame.width, frame.height, stripWidth, if (lowRam) LOW_RAM_STRIP_BYTES else STRIP_BYTES, slot)
        } ?: return null
        if (handle == 0L) return null
        try {
            val info = TachirisRsNative.n_stripInfo(handle) ?: return null
            // RC18-10: never trust native counts without bounds.
            if (info.size < 2 || info[0] <= 0 || info[0] > 4096 || info[1] <= 0) return null
            val count = info[0]
            if (info.size < 2 + count) return null
            val width = info[1]
            val strips = ArrayList<Bitmap>(count)
            fun fail(): List<Bitmap>? {
                strips.forEach { it.recycle() }
                return null
            }
            for (i in 0 until count) {
                val height = info[2 + i]
                if (height <= 0 || width.toLong() * height > Int.MAX_VALUE) return fail()
                val pixels = RustNative.bridge { slot ->
                    TachirisRsNative.n_nextStrip(handle, slot)
                } ?: return fail()
                if (pixels.size != width * height) return fail()
                // SY -->
                // Low-RAM profile: RGB565 strips (half the bytes) unless
                // the page uses transparency, which RGB565 cannot hold.
                val stripConfig = if (lowRam && pixels.all { it ushr 24 == 0xFF }) {
                    Bitmap.Config.RGB_565
                } else {
                    Bitmap.Config.ARGB_8888
                }
                // SY <--
                strips.add(Bitmap.createBitmap(pixels, width, height, stripConfig))
            }
            return strips
        } finally {
            TachirisRsNative.n_endStrips(handle)
        }
    }
    // SY <--

    /** Trims uniform-color rows from the first/last strip (crop borders). */
    private fun trimStripBorders(strips: List<Bitmap>): List<Bitmap> {
        if (strips.isEmpty()) return strips
        fun uniformRow(bitmap: Bitmap, y: Int): Boolean {
            val first = bitmap.getPixel(0, y)
            val step = maxOf(1, bitmap.width / 32)
            var x = step
            while (x < bitmap.width) {
                if (bitmap.getPixel(x, y) != first) return false
                x += step
            }
            return true
        }
        val result = strips.toMutableList()
        val first = result.first()
        var top = 0
        while (top < first.height - 1 && uniformRow(first, top)) top++
        if (top > 0) {
            result[0] = Bitmap.createBitmap(first, 0, top, first.width, first.height - top)
            first.recycle()
        }
        val last = result.last()
        var bottom = last.height - 1
        while (bottom > 0 && uniformRow(last, bottom)) bottom--
        if (bottom < last.height - 1) {
            result[result.lastIndex] = Bitmap.createBitmap(last, 0, 0, last.width, bottom + 1)
            last.recycle()
        }
        return result
    }

    class Factory(/* SY --> */ private val cbzCrypto: CbzCrypto /* SY <-- */) : Decoder.Factory {
        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
            // Animated HEIF/AVIF/JXL must reach Coil's animated decoder, not
            // this still-frame decoder.
            if (!options.newDecoder && !options.webtoonStrips && isAnimatedExotic(result.source.source())) {
                return null
            }
            return if (options.newDecoder || options.webtoonStrips || isApplicable(result.source.source())) {
                ImageDecoder(result.source, options, /* SY --> */ cbzCrypto /* SY <-- */)
            } else {
                null
            }
        }

        private fun isAnimatedExotic(source: BufferedSource): Boolean {
            val head = source.peek().use { it.readByteArray(minOf(it.buffer.size, 4096L)) }
            val text = head.decodeToString()
            return "avis" in text || "msf1" in text || "jxla" in text || ("anim" in text && "ftyp" in text)
        }

        private fun isApplicable(source: BufferedSource): Boolean {
            val type = source.peek().inputStream().use {
                ImageUtil.findImageType(it)
            }
            // SY -->
            source.peek().inputStream().use { stream ->
                if (cbzCrypto.detectCoverImageArchive(stream)) return true
            }
            // SY <--
            return when (type) {
                ImageUtil.ImageType.AVIF,
                ImageUtil.ImageType.JXL,
                ImageUtil.ImageType.HEIF,
                ImageUtil.ImageType.JP2,
                -> true

                else -> false
            }
        }

        override fun equals(other: Any?) = other is Factory

        override fun hashCode() = javaClass.hashCode()
    }
}

private const val STRIP_BYTES = 4 * 1024 * 1024

private const val MAX_PAGE_BYTES = 128 * 1024 * 1024

// SY -->
private const val LOW_RAM_MAX_PAGE_BYTES = 48 * 1024 * 1024
private const val LOW_RAM_STRIP_BYTES = 2 * 1024 * 1024
// SY <--

private const val MAX_STRIP_WIDTH = 4096

// Each decode holds the whole native frame until its strips are copied, and the reader loads pages ahead in parallel
private val stripDecodes = Semaphore(1)

// SY -->
private fun ArchiveReader.getCoverStream(): BufferedInputStream? {
    getInputStream(CbzCrypto.DEFAULT_COVER_NAME)?.use { stream ->
        if (ImageUtil.isImage(CbzCrypto.DEFAULT_COVER_NAME) { stream }) {
            return getInputStream(CbzCrypto.DEFAULT_COVER_NAME)?.buffered()
        }
    }
    return null
}
// SY <--
