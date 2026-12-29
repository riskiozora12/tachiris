package eu.kanade.tachiyomi

import androidx.work.WorkInfo
import eu.kanade.tachiyomi.data.download.DownloadRestoreDisposition
import eu.kanade.tachiyomi.data.download.downloadRestoreDisposition
import eu.kanade.tachiyomi.data.download.downloadRetryDelaySeconds
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.extension.util.InstallJobRegistry
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.parseRetryAfterSeconds
import eu.kanade.tachiyomi.util.system.isPendingOrRunningState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

/** Audit putaran 3 HIGH seams: expectations from the audit scenarios. */
class Audit3HighTest {

    @Test
    fun `queued or blocked manual work counts as active, finished does not`() {
        assertTrue(isPendingOrRunningState(WorkInfo.State.ENQUEUED))
        assertTrue(isPendingOrRunningState(WorkInfo.State.BLOCKED))
        assertTrue(isPendingOrRunningState(WorkInfo.State.RUNNING))
        assertFalse(isPendingOrRunningState(WorkInfo.State.SUCCEEDED))
        assertFalse(isPendingOrRunningState(WorkInfo.State.FAILED))
        assertFalse(isPendingOrRunningState(WorkInfo.State.CANCELLED))
    }

    @Test
    fun `download retry never retries permanent http errors`() {
        assertNull(downloadRetryDelaySeconds(HttpException(404), attempt = 0))
        assertNull(downloadRetryDelaySeconds(HttpException(403), attempt = 0))
        assertNull(downloadRetryDelaySeconds(HttpException(416), attempt = 0))
    }

    @Test
    fun `download retry honours Retry-After and gives up on a long ban`() {
        assertEquals(30L, downloadRetryDelaySeconds(HttpException(429, retryAfterSeconds = 30), attempt = 0))
        assertNull(downloadRetryDelaySeconds(HttpException(429, retryAfterSeconds = 300), attempt = 0))
        // No header: fall back to the normal backoff, still bounded.
        assertEquals(2L, downloadRetryDelaySeconds(HttpException(429), attempt = 0))
    }

    @Test
    fun `download retry keeps bounded backoff for transient failures`() {
        assertEquals(2L, downloadRetryDelaySeconds(IOException("reset"), attempt = 0))
        assertEquals(4L, downloadRetryDelaySeconds(HttpException(503), attempt = 1))
        assertEquals(8L, downloadRetryDelaySeconds(HttpException(500), attempt = 2))
        assertNull(downloadRetryDelaySeconds(IOException("reset"), attempt = 3))
    }

    @Test
    fun `Retry-After parsing is capped and rejects junk`() {
        assertEquals(30L, parseRetryAfterSeconds("30"))
        assertEquals(0L, parseRetryAfterSeconds("0"))
        assertNull(parseRetryAfterSeconds(null))
        assertNull(parseRetryAfterSeconds("soon"))
        assertNull(parseRetryAfterSeconds("-5"))
        // Overflow-sized values must not wrap to a tiny/negative delay.
        assertEquals(86_400L, parseRetryAfterSeconds("9999999999999999"))
    }

    @Test
    fun `download queue entry with unloaded source is kept, not deleted`() {
        assertEquals(
            DownloadRestoreDisposition.KEEP,
            downloadRestoreDisposition(mangaExists = true, sourceLoaded = false, chapterExists = true),
        )
        assertEquals(
            DownloadRestoreDisposition.RESTORE,
            downloadRestoreDisposition(mangaExists = true, sourceLoaded = true, chapterExists = true),
        )
        assertEquals(
            DownloadRestoreDisposition.DROP,
            downloadRestoreDisposition(mangaExists = false, sourceLoaded = false, chapterExists = false),
        )
        assertEquals(
            DownloadRestoreDisposition.DROP,
            downloadRestoreDisposition(mangaExists = true, sourceLoaded = true, chapterExists = false),
        )
    }

    @Test
    fun `installer registry old job completion cannot evict its replacement`() {
        val registry = InstallJobRegistry()
        val job1 = Job()
        val step1 = MutableStateFlow<InstallStep>(InstallStep.Pending)
        val job2 = Job()
        val step2 = MutableStateFlow<InstallStep>(InstallStep.Pending)

        assertNull(registry.register("pkg.a", job1, step1, downloadId = 1L))
        val previous = registry.register("pkg.a", job2, step2, downloadId = 2L)
        assertSame(job1, previous?.job)

        // Old flow finishing late must not remove the replacement.
        registry.unregister("pkg.a", job1, downloadId = 1L)
        val cancelled = registry.cancel("pkg.a")
        assertSame(job2, cancelled?.job)
        assertEquals(2L, cancelled?.downloadId)
        assertNull(registry.cancel("pkg.a"))

        // Hash-colliding packages keep separate steps/ids.
        registry.register("pkg.b", Job(), MutableStateFlow(InstallStep.Pending), downloadId = 3L)
        registry.register("pkg.c", Job(), MutableStateFlow(InstallStep.Pending), downloadId = 4L)
        assertEquals(3L, registry.cancel("pkg.b")?.downloadId)
        assertEquals(4L, registry.cancel("pkg.c")?.downloadId)
    }
}
