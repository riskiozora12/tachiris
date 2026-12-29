package eu.kanade.tachiyomi.data.track

import eu.kanade.tachiyomi.data.database.models.Track
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TrackerStatusAudit19Test {

    private fun track(status: Long, total: Long, read: Double) = Track.create(1L).apply {
        this.status = status
        total_chapters = total
        last_chapter_read = read
        finished_reading_date = 1234L
    }

    @Test
    fun `P19-101 completed drops to reading when new chapters appear`() {
        val t = track(status = 2L, total = 110L, read = 101.0)
        reopenCompletedIfNewChapters(t, didReadChapter = true, completionStatus = 2L, readingStatus = 1L)
        assertEquals(1L, t.status)
        assertEquals(0L, t.finished_reading_date)
    }

    @Test
    fun `P19-101 completed stays when rereading last chapter`() {
        val t = track(status = 2L, total = 100L, read = 100.0)
        reopenCompletedIfNewChapters(t, didReadChapter = true, completionStatus = 2L, readingStatus = 1L)
        assertEquals(2L, t.status)
        assertEquals(1234L, t.finished_reading_date)
    }

    @Test
    fun `P19-101 no change without reading or unknown total`() {
        val a = track(status = 2L, total = 110L, read = 101.0)
        reopenCompletedIfNewChapters(a, didReadChapter = false, completionStatus = 2L, readingStatus = 1L)
        assertEquals(2L, a.status)
        val b = track(status = 2L, total = 0L, read = 101.0)
        reopenCompletedIfNewChapters(b, didReadChapter = true, completionStatus = 2L, readingStatus = 1L)
        assertEquals(2L, b.status)
    }

    @Test
    fun `P19-110 start date stamped for prologue progress`() {
        val t = track(status = 1L, total = 10L, read = 0.5)
        stampStartDateIfUnset(t, nowMillis = 999L)
        assertEquals(999L, t.started_reading_date)
    }

    @Test
    fun `P19-110 existing start date never overwritten and zero progress not stamped`() {
        val t = track(status = 1L, total = 10L, read = 1.0).apply { started_reading_date = 555L }
        stampStartDateIfUnset(t, nowMillis = 999L)
        assertEquals(555L, t.started_reading_date)
        val z = track(status = 1L, total = 10L, read = 0.0)
        stampStartDateIfUnset(z, nowMillis = 999L)
        assertEquals(0L, z.started_reading_date)
    }
}
