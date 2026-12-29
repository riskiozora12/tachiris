package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import io.mockk.mockk
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

/**
 * SY-specific file
 */
class LegacyMergeTest {

    private class TestSyncService(prefs: SyncPreferences) :
        SyncService(mockk<Context>(relaxed = true), Json, prefs) {
        override suspend fun doSync(
            syncData: SyncData,
            full: Boolean,
            itemsMode: Boolean,
            knownFields: String?,
        ): SyncResult = error("not used")

        fun merge(local: SyncData, remote: SyncData): SyncData = mergeSyncData(local, remote)
    }

    private fun service(settings: SyncSettings): TestSyncService {
        val prefs = SyncPreferences(InMemoryPreferenceStore())
        prefs.setSyncSettings(settings)
        // The device synced before, so old remote entries would normally be
        // dropped by the last-sync gate.
        prefs.lastSyncTimestamp.set(1_700_000_000_000)
        return TestSyncService(prefs)
    }

    private fun remoteBackup() = Backup(
        backupManga = listOf(
            BackupManga(source = 1, url = "/a", title = "A", lastModifiedAt = 100, version = 5),
        ),
        backupCategories = listOf(BackupCategory(name = "Reading", order = 1, lastModifiedAt = 100)),
    )

    @Test
    fun `turning the library off keeps the remote library in the merged result`() {
        val merged = service(SyncSettings(libraryEntries = false)).merge(
            SyncData(backup = Backup()),
            SyncData(backup = remoteBackup()),
        )

        assertEquals(listOf("/a"), merged.backup!!.backupManga.map { it.url })
    }

    @Test
    fun `turning categories off keeps the remote categories`() {
        val merged = service(SyncSettings(categories = false)).merge(
            SyncData(backup = Backup(backupManga = remoteBackup().backupManga)),
            SyncData(backup = remoteBackup()),
        )

        assertEquals(listOf("Reading"), merged.backup!!.backupCategories.map { it.name })
    }

    @Test
    fun `a local winner keeps remote tracking when tracking is off`() {
        val remote = remoteBackup().apply {
            backupManga[0].tracking = listOf(BackupTracking(syncId = 1, libraryId = 42))
            backupManga[0].customTitle = "Custom"
        }
        val local = Backup(
            backupManga = listOf(
                BackupManga(source = 1, url = "/a", title = "A2", lastModifiedAt = 200, version = 5),
            ),
            backupCategories = listOf(BackupCategory(name = "Reading", order = 1, lastModifiedAt = 100)),
        )

        val merged = service(SyncSettings(tracking = false, customInfo = false)).merge(
            SyncData(backup = local),
            SyncData(backup = remote),
        )

        val manga = merged.backup!!.backupManga.single()
        assertEquals("A2", manga.title)
        assertEquals(listOf(42L), manga.tracking.map { it.libraryId })
        assertEquals("Custom", manga.customTitle)
    }
}
