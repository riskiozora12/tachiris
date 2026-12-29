package mihon.core.archive

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * SY-specific file
 * A4C2-01/02 + F8-04: caps against zip-bomb archives. A small CBZ/EPUB must
 * not be able to fill the disk or OOM the app just by being opened, so every
 * automatic extraction (ComicInfo, cover, EPUB metadata) and every entry read
 * through [ArchiveReader] is bounded by entry count, per-entry size, total
 * decompressed size, and expansion ratio against the compressed archive size.
 */
object ArchiveLimits {
    /** Chapters with more entries than this are treated as hostile/corrupt. */
    const val MAX_ENTRIES = 10_000

    /** ComicInfo.xml / EPUB container+OPF+XHTML / legacy JSON metadata. */
    const val MAX_METADATA_BYTES = 5L * 1024 * 1024

    /** Automatically copied cover image. */
    const val MAX_COVER_BYTES = 32L * 1024 * 1024

    /** Any single entry read through the archive reader (e.g. one page). */
    const val MAX_ENTRY_BYTES = 256L * 1024 * 1024

    /** Total decompressed bytes read through one archive stream. */
    const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024

    /** Max decompressed/compressed expansion before it counts as a bomb. */
    const val MAX_RATIO = 100L

    // Floors so a legit small archive (one incompressible page, stored entry)
    // is never rejected by ratio alone; the absolute caps still bound it.
    private const val MIN_ENTRY_LIMIT = 32L * 1024 * 1024
    private const val MIN_TOTAL_LIMIT = 256L * 1024 * 1024

    fun entryLimit(compressedSize: Long): Long = ratioLimit(compressedSize, MIN_ENTRY_LIMIT, MAX_ENTRY_BYTES)

    fun totalLimit(compressedSize: Long): Long = ratioLimit(compressedSize, MIN_TOTAL_LIMIT, MAX_TOTAL_BYTES)

    private fun ratioLimit(compressedSize: Long, floor: Long, cap: Long): Long {
        if (compressedSize <= 0) return floor
        if (compressedSize >= cap / MAX_RATIO) return cap
        return maxOf(floor, compressedSize * MAX_RATIO)
    }
}

class ArchiveLimitExceededException(message: String) : IOException(message)

/**
 * Counts entries and decompressed bytes for one archive stream and throws
 * [ArchiveLimitExceededException] as soon as a cap is crossed, so callers
 * stop writing instead of filling the disk first and checking later.
 */
class ArchiveReadLimiter(
    compressedSize: Long,
    private val maxEntries: Int = ArchiveLimits.MAX_ENTRIES,
    private val maxEntryBytes: Long = ArchiveLimits.entryLimit(compressedSize),
    private val maxTotalBytes: Long = ArchiveLimits.totalLimit(compressedSize),
) {
    private var entries = 0
    private var entryBytes = 0L
    private var totalBytes = 0L

    fun onEntry() {
        entries++
        entryBytes = 0
        if (entries > maxEntries) {
            throw ArchiveLimitExceededException("Archive has more than $maxEntries entries")
        }
    }

    fun onBytes(count: Int) {
        if (count <= 0) return
        entryBytes += count
        totalBytes += count
        if (entryBytes > maxEntryBytes) {
            throw ArchiveLimitExceededException(
                "Archive entry expands past $maxEntryBytes bytes (zip bomb?)",
            )
        }
        if (totalBytes > maxTotalBytes) {
            throw ArchiveLimitExceededException(
                "Archive expands past $maxTotalBytes bytes in total (zip bomb?)",
            )
        }
    }
}

/** Input stream that fails instead of delivering more than [maxBytes]. */
class LimitedInputStream(
    delegate: InputStream,
    private val maxBytes: Long,
    private val label: String = "stream",
) : FilterInputStream(delegate) {
    private var delivered = 0L

    private fun account(count: Int): Int {
        if (count <= 0) return count
        delivered += count
        if (delivered > maxBytes) {
            throw ArchiveLimitExceededException("$label expands past $maxBytes bytes (zip bomb?)")
        }
        return count
    }

    override fun read(): Int {
        val result = super.read()
        if (result >= 0) account(1)
        return result
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        // Never pull more than one byte past the cap from the delegate, so a
        // bomb is stopped at the cap instead of after a huge buffer fill.
        val remaining = maxBytes - delivered
        val cappedLen = if (remaining >= len) len else (remaining + 1).toInt().coerceAtLeast(0)
        if (cappedLen == 0) {
            throw ArchiveLimitExceededException("$label expands past $maxBytes bytes (zip bomb?)")
        }
        return account(super.read(b, off, cappedLen))
    }

    override fun skip(n: Long): Long {
        // Skipping must still count: route it through read so a sparse/bomb
        // entry cannot be skipped past the cap and read from beyond it.
        var skipped = 0L
        val buffer = ByteArray(8192)
        while (skipped < n) {
            val read = read(buffer, 0, minOf(buffer.size.toLong(), n - skipped).toInt())
            if (read < 0) break
            skipped += read
        }
        return skipped
    }
}

fun InputStream.readBytesLimited(maxBytes: Long, label: String = "stream"): ByteArray {
    val out = ByteArrayOutputStream()
    LimitedInputStream(this, maxBytes, label).use { it.copyTo(out) }
    return out.toByteArray()
}

/** Copies at most [maxBytes]; throws (after writing at most the cap) beyond it. */
fun InputStream.copyToLimited(out: OutputStream, maxBytes: Long, label: String = "stream"): Long {
    return LimitedInputStream(this, maxBytes, label).use { it.copyTo(out) }
}
