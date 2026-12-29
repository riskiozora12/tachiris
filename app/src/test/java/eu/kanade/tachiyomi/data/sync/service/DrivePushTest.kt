package eu.kanade.tachiyomi.data.sync.service

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class DrivePushTest {

    @Test
    fun `push proceeds when the pulled file is unchanged`() {
        assertTrue(drivePushMayProceed("file-1", "rev-1", "file-1", "rev-1"))
    }

    @Test
    fun `push proceeds when there was no file and there still is none`() {
        assertTrue(drivePushMayProceed(null, null, null, null))
    }

    @Test
    fun `push is refused when another device synced in between`() {
        assertFalse(drivePushMayProceed("file-1", "rev-1", "file-1", "rev-2"))
    }

    @Test
    fun `push is refused when a file appeared after an empty pull`() {
        assertFalse(drivePushMayProceed(null, null, "file-1", "rev-1"))
    }

    @Test
    fun `push is refused when the pulled file disappeared or was replaced`() {
        assertFalse(drivePushMayProceed("file-1", "rev-1", null, null))
        assertFalse(drivePushMayProceed("file-1", "rev-1", "file-2", "rev-1"))
    }
}
