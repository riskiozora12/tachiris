package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.domain.sync.normalizeSyncHost
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SyncApplyP21Test {
    @Test
    fun `disabled sections with data are owed, enabled are not`() {
        val backup = Backup(
            backupManga = listOf(BackupManga()),
            backupCategories = listOf(BackupCategory()),
        )
        val owed = unappliedSections(backup, SyncSettings(libraryEntries = false), null)
        assertEquals(setOf("libraryEntries"), owed)
    }

    @Test
    fun `unknown tombstone kind is owed`() {
        val plan = deletionPlan(listOf(BackupDeletedItem(kind = "future-kind", key = "x")))
        val owed = unappliedSections(Backup(), SyncSettings(), plan)
        assertEquals(setOf("unknown:future-kind"), owed)
    }

    @Test
    fun `cosmetic host edits normalize to the same server`() {
        assertEquals("https://example.org", normalizeSyncHost(" https://example.org/ "))
        assertEquals(normalizeSyncHost("https://example.org"), normalizeSyncHost("https://example.org///"))
    }
}
