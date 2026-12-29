package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class SyncClockTest {

    private val now = 1_700_000_000L
    private val day = 86_400L

    @Test
    fun `a sane last sync is the deletion gate`() {
        assertEquals(now - day, deletionGateSeconds(now - day, now, remoteNewestModifiedSeconds = now - 60))
    }

    @Test
    fun `no last sync means no deletion inference`() {
        assertEquals(0, deletionGateSeconds(0, now, remoteNewestModifiedSeconds = now))
    }

    @Test
    fun `a last sync in the future disables deletion inference`() {
        // Clock was a day ahead at the last sync: additions from the other device, stamped with
        // real times before that future instant, must not be read as deletions.
        assertEquals(0, deletionGateSeconds(now + day, now, remoteNewestModifiedSeconds = now - 60))
    }

    @Test
    fun `a remote edit in the future disables deletion inference`() {
        // The other clock is ahead (or this one is behind): local additions carry small
        // timestamps and must not be read as deleted on the remote.
        assertEquals(0, deletionGateSeconds(now - day, now, remoteNewestModifiedSeconds = now + day))
    }

    @Test
    fun `small clock differences still allow deletion inference`() {
        assertEquals(
            now - day,
            deletionGateSeconds(now - day, now, remoteNewestModifiedSeconds = now + 120),
        )
    }

    @Test
    fun `a delta starting in the future is stuck`() {
        assertTrue(deltaStartIsInFuture(now + day, now))
        assertFalse(deltaStartIsInFuture(now - day, now))
        assertFalse(deltaStartIsInFuture(now + 120, now))
        assertFalse(deltaStartIsInFuture(0, now))
    }

    @Test
    fun `a future tombstone is clamped to shortly after now`() {
        assertEquals(now + SYNC_CLOCK_SKEW_TOLERANCE_SECONDS, clampTombstoneActionTime(now + day, now))
        assertEquals(now - day, clampTombstoneActionTime(now - day, now))
    }
}
