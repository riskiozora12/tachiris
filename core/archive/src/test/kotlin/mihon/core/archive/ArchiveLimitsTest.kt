package mihon.core.archive

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * SY-specific file
 */

class ArchiveLimitsTest {

    /** Small zip-bomb fixture: ~2 KB compressed expanding to 2 MB of zeros. */
    private fun zipBombFixture(entryName: String = "ComicInfo.xml", expandedBytes: Int = 2_000_000): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(entryName))
            zip.write(ByteArray(expandedBytes))
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun `zip bomb fixture really is a bomb`() {
        val fixture = zipBombFixture()
        // Independent expectation: deflate of zeros expands roughly 1000x.
        (fixture.size < 10_000) shouldBe true
    }

    @Test
    fun `limited copy stops a zip bomb at the cap instead of writing it all`() {
        val fixture = zipBombFixture()
        val written = ByteArrayOutputStream()
        assertThrows<ArchiveLimitExceededException> {
            ZipInputStream(ByteArrayInputStream(fixture)).use { zip ->
                zip.nextEntry
                zip.copyToLimited(written, maxBytes = 64 * 1024, label = "ComicInfo.xml")
            }
        }
        (written.size() <= 64 * 1024) shouldBe true
    }

    @Test
    fun `readBytesLimited rejects oversized metadata but accepts exactly the cap`() {
        val cap = 1024L
        ByteArrayInputStream(ByteArray(cap.toInt())).readBytesLimited(cap).size shouldBe cap.toInt()
        assertThrows<ArchiveLimitExceededException> {
            ByteArrayInputStream(ByteArray(cap.toInt() + 1)).readBytesLimited(cap)
        }
    }

    @Test
    fun `entry count cap rejects archives with too many entries`() {
        val limiter = ArchiveReadLimiter(compressedSize = 1_000, maxEntries = 3)
        repeat(3) { limiter.onEntry() }
        assertThrows<ArchiveLimitExceededException> { limiter.onEntry() }
    }

    @Test
    fun `per-entry and total caps reject expansion past the ratio limit`() {
        val limiter = ArchiveReadLimiter(
            compressedSize = 1_000,
            maxEntries = 10,
            maxEntryBytes = 100,
            maxTotalBytes = 150,
        )
        limiter.onEntry()
        limiter.onBytes(100)
        assertThrows<ArchiveLimitExceededException> { limiter.onBytes(1) }

        val totalLimiter = ArchiveReadLimiter(
            compressedSize = 1_000,
            maxEntries = 10,
            maxEntryBytes = 100,
            maxTotalBytes = 150,
        )
        totalLimiter.onEntry()
        totalLimiter.onBytes(100)
        totalLimiter.onEntry()
        assertThrows<ArchiveLimitExceededException> { totalLimiter.onBytes(51) }
    }

    @Test
    fun `ratio limit floors for small archives and caps for large ones`() {
        // A tiny archive may still hold one legit 32 MiB page...
        ArchiveLimits.entryLimit(2_000) shouldBe 32L * 1024 * 1024
        // ...a 1 MiB archive is bounded by 100x expansion...
        ArchiveLimits.entryLimit(1024 * 1024) shouldBe 100L * 1024 * 1024
        // ...and no single entry ever exceeds the absolute cap.
        ArchiveLimits.entryLimit(1024L * 1024 * 1024) shouldBe ArchiveLimits.MAX_ENTRY_BYTES
        ArchiveLimits.totalLimit(1024L * 1024 * 1024) shouldBe ArchiveLimits.MAX_TOTAL_BYTES
    }

    @Test
    fun `limited stream counts skipped bytes too`() {
        val stream = LimitedInputStream(ByteArrayInputStream(ByteArray(2_000)), maxBytes = 1_000)
        assertThrows<ArchiveLimitExceededException> { stream.skip(2_000) }
    }
}
