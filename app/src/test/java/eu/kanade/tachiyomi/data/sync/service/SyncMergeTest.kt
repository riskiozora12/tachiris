package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergedEntry
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class SyncMergeTest {

    @Test
    fun `loser history tracking categories and merged entries survive`() {
        val winner = BackupManga(
            source = 1,
            url = "/m",
            version = 5,
            lastModifiedAt = 100,
            history = listOf(BackupHistory(url = "/c1", lastRead = 10, readDuration = 5)),
            tracking = listOf(BackupTracking(syncId = 2, lastChapterRead = 3f)),
            excludedScanlators = listOf("a"),
        )
        val loser = BackupManga(
            source = 1,
            url = "/m",
            version = 4,
            lastModifiedAt = 90,
            notes = "loser notes",
            history = listOf(
                BackupHistory(url = "/c1", lastRead = 20, readDuration = 7),
                BackupHistory(url = "/c2", lastRead = 30, readDuration = 1),
            ),
            tracking = listOf(
                BackupTracking(syncId = 2, lastChapterRead = 9f),
                BackupTracking(syncId = 7, lastChapterRead = 1f),
            ),
            excludedScanlators = listOf("b"),
            mergedEntries = listOf(BackupMergedEntry(mangaUrl = "/other", mangaSourceId = 3)),
        )

        val merged = mergeLoserIntoWinner(winner, loser, listOf(1L), listOf(2L))

        assertEquals(listOf(1L, 2L), merged.categories)
        assertEquals(
            mapOf("/c1" to 20L, "/c2" to 30L),
            merged.history.associate { it.url to it.lastRead },
        )
        // Further-read tracking wins even from the losing side; the
        // loser-only tracker is kept.
        assertEquals(
            mapOf(2 to 9f, 7 to 1f),
            merged.tracking.associate { it.syncId to it.lastChapterRead },
        )
        assertEquals(listOf("a", "b"), merged.excludedScanlators)
        assertEquals(1, merged.mergedEntries.size)
        assertEquals("loser notes", merged.notes)
        assertEquals(5L, merged.version)
    }

    @Test
    fun `winner scalar fields are not overwritten by loser`() {
        val winner = BackupManga(source = 1, url = "/m", version = 5, notes = "winner notes")
        val loser = BackupManga(source = 1, url = "/m", version = 4, notes = "loser notes")

        val merged = mergeLoserIntoWinner(winner, loser, emptyList(), emptyList())

        assertEquals("winner notes", merged.notes)
    }

    @Test
    fun `extension stores merge by index url with local winning`() {
        val local = listOf(
            BackupExtensionStore(indexUrl = "https://a", name = "A", signingKey = "local-key"),
        )
        val remote = listOf(
            BackupExtensionStore(indexUrl = "https://a", name = "A", signingKey = "remote-key"),
            BackupExtensionStore(indexUrl = "https://b", name = "B", signingKey = "b-key"),
        )

        val merged = mergeExtensionStores(local, remote)

        assertEquals(2, merged.size)
        assertEquals("local-key", merged.first { it.indexUrl == "https://a" }.signingKey)
        assertEquals("b-key", merged.first { it.indexUrl == "https://b" }.signingKey)
    }

    @Test
    fun `feeds merge without duplicates`() {
        val local = listOf(BackupFeed(source = 1, global = true))
        val remote = listOf(
            BackupFeed(source = 1, global = true),
            BackupFeed(source = 2, global = false, savedSearchName = "x"),
        )

        assertEquals(2, mergeFeeds(local, remote).size)
        assertEquals(0, mergeFeeds(null, null).size)
    }
}
