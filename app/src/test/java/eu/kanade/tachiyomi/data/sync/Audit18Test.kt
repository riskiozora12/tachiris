package eu.kanade.tachiyomi.data.sync

import eu.kanade.presentation.more.settings.screen.isCleartextRemoteSyncHost
import eu.kanade.tachiyomi.ui.reader.model.DownloadStream
import exh.util.normalizeDataSaverServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Instant

/** Audit putaran 18 regression tests (seams murni). */
class Audit18Test {

    @Test
    fun `P18-104 future last full sync is due`() {
        val now = Instant.fromEpochMilliseconds(1_800_000_000_000)
        assertTrue(
            fullSyncDue(
                cursor = 5,
                fullRequested = false,
                lastFullSyncMillis = now.toEpochMilliseconds() + 86_400_000,
                settingsRecorded = true,
                now = now,
            ),
        )
    }

    @Test
    fun `P18-101 skipped preference is not settled`() {
        val id = appPreferenceItemId("download_new_categories")
        val record = settledSettings(
            stored = null,
            covers = setOf("appSettings"),
            sent = emptyMap(),
            answered = mapOf(id to "remote"),
            before = mapOf(id to "local"),
            after = mapOf(id to "local"),
            answerIsFull = false,
        )
        assertFalse(record.fingerprints.containsKey(id))
    }

    @Test
    fun `P18-101 applied preference is settled`() {
        val id = appPreferenceItemId("theme")
        val record = settledSettings(
            stored = null,
            covers = setOf("appSettings"),
            sent = emptyMap(),
            answered = mapOf(id to "remote"),
            before = mapOf(id to "local"),
            after = mapOf(id to "applied"),
            answerIsFull = false,
        )
        assertEquals("applied", record.fingerprints[id])
    }

    @Test
    fun `P18-105 cleartext remote host detection`() {
        assertTrue(isCleartextRemoteSyncHost("http://sync.example.com"))
        assertFalse(isCleartextRemoteSyncHost("https://sync.example.com"))
        assertFalse(isCleartextRemoteSyncHost("http://192.168.1.10:8080"))
        assertFalse(isCleartextRemoteSyncHost("http://localhost:8080"))
    }

    @Test
    fun `RC18-09 datasaver server normalization`() {
        assertEquals("", normalizeDataSaverServer("proxy.example.com"))
        assertEquals("", normalizeDataSaverServer(" https://exa mple.com "))
        assertEquals("https://proxy.example.com", normalizeDataSaverServer(" https://proxy.example.com/ "))
    }

    @Test
    fun `D-RC18-3 download stream reader bounds and close`() {
        val stream = DownloadStream()
        stream.append(byteArrayOf(1, 2, 3), 0, 3)
        stream.finish()
        val reader = stream.reader()
        assertThrows(IndexOutOfBoundsException::class.java) { reader.read(ByteArray(2), 1, 2) }
        reader.close()
        assertEquals(-1, reader.read(ByteArray(2), 0, 2))
        assertTrue(reader.ended)
    }
}
