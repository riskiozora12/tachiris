package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.SourceCategory
import kotlin.time.Instant

/**
 * SY-specific file
 */
class SyncDeltaTest {

    private fun manga(url: String, modifiedAt: Long, vararg chapters: BackupChapter) = BackupManga(
        source = 1,
        url = url,
        title = url,
        lastModifiedAt = modifiedAt,
        chapters = chapters.toList(),
    )

    private fun chapter(url: String, modifiedAt: Long) = BackupChapter(
        url = url,
        name = url,
        lastModifiedAt = modifiedAt,
    )

    @Test
    fun `keeps only what changed since the last upload`() {
        val mangas = listOf(
            manga("/old", 10, chapter("/old/1", 10)),
            manga("/touched", 50, chapter("/touched/1", 10), chapter("/touched/2", 50)),
            manga("/chapter-only", 10, chapter("/chapter-only/1", 60)),
            manga("/boundary", 40),
        )

        val delta = changedSince(mangas, since = 40)

        assertEquals(listOf("/touched", "/chapter-only", "/boundary"), delta.map { it.url })
        assertEquals(listOf("/touched/2"), delta[0].chapters.map { it.url })
        assertEquals(listOf("/chapter-only/1"), delta[1].chapters.map { it.url })
        assertTrue(delta[2].chapters.isEmpty())
    }

    @Test
    fun `a read entry is recognised by read chapter, progress, or history`() {
        val read = manga("/read", 10, BackupChapter(url = "/read/1", name = "1", read = true))
        val progress = manga("/progress", 10, BackupChapter(url = "/progress/1", name = "1", lastPageRead = 3))
        val historyOnly = manga("/history", 10).apply { history = listOf(BackupHistory("/history/1", 100, 5)) }
        val untouched = manga("/untouched", 10, chapter("/untouched/1", 10))

        assertTrue(read.hasReadProgress())
        assertTrue(progress.hasReadProgress())
        assertTrue(historyOnly.hasReadProgress())
        assertFalse(untouched.hasReadProgress())
    }

    @Test
    fun `everything is changed since zero`() {
        val mangas = listOf(manga("/a", 0, chapter("/a/1", 0)), manga("/b", 5))

        assertEquals(2, changedSince(mangas, since = 0).size)
        assertEquals(1, changedSince(mangas, since = 0)[0].chapters.size)
    }

    @Test
    fun `categories compare by content, not identity`() {
        val local = listOf(BackupCategory(name = "Reading", order = 0, id = 3, uid = 7, lastModifiedAt = 10))
        val same = listOf(BackupCategory(name = "Reading", order = 0, id = 9, uid = 7, lastModifiedAt = 99))

        assertFalse(categoriesDiffer(local, same))
        assertTrue(categoriesDiffer(local, listOf(BackupCategory(name = "Renamed", order = 0, uid = 7))))
        assertTrue(categoriesDiffer(local, listOf(BackupCategory(name = "Reading", order = 1, uid = 7))))
        assertTrue(categoriesDiffer(local, emptyList()))
    }

    @Test
    fun `source categories compare by content, not identity`() {
        val local = listOf(BackupSourceCategory(name = "Webtoons", order = 0, id = 3, uid = 7, sourceIds = listOf(1, 2)))
        val same = listOf(BackupSourceCategory(name = "Webtoons", order = 0, id = 9, uid = 7, sourceIds = listOf(1, 2)))

        assertFalse(sourceCategoriesDiffer(local, same))
        assertTrue(sourceCategoriesDiffer(local, listOf(BackupSourceCategory(name = "Renamed", order = 0, uid = 7))))
        assertTrue(sourceCategoriesDiffer(local, listOf(BackupSourceCategory(name = "Webtoons", order = 1, uid = 7))))
        assertTrue(sourceCategoriesDiffer(local, emptyList()))
    }

    @Test
    fun `a local source category the answer lists is kept`() {
        val local = listOf(SourceCategory(id = 3, name = "Webtoons", order = 0, uid = 7))
        val listed = listOf(BackupSourceCategory(name = "Webtoons", uid = 7))

        assertEquals(emptyList<SourceCategory>(), sourceCategoriesDeletedRemotely(local, listed))
    }

    @Test
    fun `a source category renamed on another device is kept by its uid`() {
        val local = listOf(SourceCategory(id = 3, name = "Webtoons", order = 0, uid = 7))
        val listed = listOf(BackupSourceCategory(name = "Manhwa", uid = 7))

        assertEquals(emptyList<SourceCategory>(), sourceCategoriesDeletedRemotely(local, listed))
    }

    @Test
    fun `a source category created again on another device is kept by its name`() {
        val local = listOf(SourceCategory(id = 3, name = "Webtoons", order = 0, uid = 7))
        val listed = listOf(BackupSourceCategory(name = "Webtoons", uid = 9))

        assertEquals(emptyList<SourceCategory>(), sourceCategoriesDeletedRemotely(local, listed))
    }

    @Test
    fun `a local source category missing from the listed ones was deleted remotely`() {
        val webtoons = SourceCategory(id = 3, name = "Webtoons", order = 0, uid = 7)
        val scanlators = SourceCategory(id = 4, name = "Scanlators", order = 1, uid = 8)
        val listed = listOf(BackupSourceCategory(name = "Webtoons", uid = 7))

        assertEquals(listOf(scanlators), sourceCategoriesDeletedRemotely(listOf(webtoons, scanlators), listed))
    }

    @Test
    fun `an answer that lists no source categories deletes none`() {
        val local = listOf(SourceCategory(id = 3, name = "Webtoons", order = 0, uid = 7))

        assertEquals(emptyList<SourceCategory>(), sourceCategoriesDeletedRemotely(local, emptyList()))
    }

    // A v2 delta response can carry categories but no manga; that must decode as an empty list.
    @Test
    fun `decodes a response without manga`() {
        val bytes = ProtoBuf.encodeToByteArray(
            Backup.serializer(),
            Backup(backupCategories = listOf(BackupCategory(name = "Reading", uid = 7))),
        )

        val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes)
        assertTrue(decoded.backupManga.isEmpty())
        assertEquals("Reading", decoded.backupCategories.single().name)

        val empty = ProtoBuf.decodeFromByteArray(Backup.serializer(), ByteArray(0))
        assertTrue(empty.backupManga.isEmpty())
    }

    @Test
    fun `chapter tombstone key matches the server key and survives the JSON body`() {
        val key = chapterTombstoneKey(
            sourceId = 9999999999,
            mangaUrl = "/e2e/E2E Alpha/01",
            chapterUrl = "/e2e/E2E Alpha/01/ch01",
        )

        assertEquals(
            "9999999999|/e2e/E2E Alpha/01\u001f/e2e/E2E Alpha/01/ch01",
            key,
        )

        val oddKey = chapterTombstoneKey(
            sourceId = 7,
            mangaUrl = "/manga/t\"a\u0001",
            chapterUrl = "/c/x\n\t—",
        )
        val serializer = ListSerializer(String.serializer())
        assertEquals(
            listOf(oddKey),
            Json.decodeFromString(serializer, Json.encodeToString(serializer, listOf(oddKey))),
        )
    }

    private fun local(
        favorite: Boolean = true,
        version: Long = 3,
        chapters: List<Chapter> = listOf(Chapter.create().copy(url = "/c1", version = 2)),
        lastRead: Map<String, Long> = mapOf("/c1" to 100L),
    ) = LocalMangaState(
        manga = Manga.create().copy(favoriteAt = Instant.fromEpochSeconds(1).takeIf { favorite }, version = version),
        chapters = chapters,
        categoryOrders = emptySet(),
        lastReadByChapterUrl = lastRead,
    )

    private fun remote(
        favorite: Boolean = true,
        version: Long = 3,
        history: List<BackupHistory> = listOf(BackupHistory(url = "/c1", lastRead = 100L)),
    ) = BackupManga(
        source = 1,
        url = "/m",
        favorite = favorite,
        version = version,
        chapters = listOf(BackupChapter(url = "/c1", version = 2)),
        history = history,
    )

    @Test
    fun `an unchanged manga needs no restore`() {
        assertFalse(needsRestore(local(), remote()))
    }

    @Test
    fun `a library removal from the server needs a restore`() {
        assertTrue(needsRestore(local(favorite = true), remote(favorite = false)))
    }

    @Test
    fun `a newer manga version needs a restore`() {
        assertTrue(needsRestore(local(version = 3), remote(version = 4)))
    }

    @Test
    fun `a chapter version change needs a restore`() {
        assertTrue(needsRestore(local(chapters = listOf(Chapter.create().copy(url = "/c1", version = 1))), remote()))
    }

    @Test
    fun `newer reading history alone needs a restore`() {
        assertTrue(needsRestore(local(), remote(history = listOf(BackupHistory(url = "/c1", lastRead = 200L)))))
    }

    @Test
    fun `older reading history needs no restore`() {
        assertFalse(needsRestore(local(), remote(history = listOf(BackupHistory(url = "/c1", lastRead = 50L)))))
    }

    // SY -->
    @Test
    fun `notes edit at the same version needs a restore`() {
        val remote = remote().apply { notes = "edited on the other device" }
        assertTrue(needsRestore(local(), remote))
    }

    @Test
    fun `custom title at the same version needs a restore`() {
        val remote = remote().apply { customTitle = "Custom" }
        assertTrue(needsRestore(local(), remote))
    }

    @Test
    fun `tracking progress at the same version needs a restore`() {
        val remote = remote().apply {
            tracking = listOf(BackupTracking(syncId = 2, lastChapterRead = 9f, status = 1, score = 8f))
        }
        assertTrue(needsRestore(local(), remote))

        val localWithTrack = local().let {
            LocalMangaState(
                manga = it.manga,
                chapters = it.chapters,
                categoryOrders = it.categoryOrders,
                lastReadByChapterUrl = it.lastReadByChapterUrl,
                tracking = mapOf(2L to Triple(9.0, 1L, 8.0)),
            )
        }
        assertFalse(needsRestore(localWithTrack, remote))
    }
    // SY <--
}
