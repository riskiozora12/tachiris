package tachiyomi.data.history

import app.cash.sqldelight.async.coroutines.awaitAsList
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.data.InMemoryDatabase

/**
 * SY-specific file
 */
class HistoryDeletionTest {

    private val db = InMemoryDatabase()
    private val repository = HistoryRepositoryImpl(db.database)

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `a tombstone newer than the local read deletes the row`() = runTest {
        create()
        insertHistory(chapterId = 11, readAt = 1_700_000_050_000L)

        repository.deleteHistory(listOf(11L), actionTimeSeconds = 1_700_000_100L)

        remainingChapterIds().shouldBeEmpty()
    }

    @Test
    fun `a tombstone older than the local read keeps the row`() = runTest {
        create()
        insertHistory(chapterId = 11, readAt = 1_700_000_050_000L)

        repository.deleteHistory(listOf(11L), actionTimeSeconds = 1_700_000_000L)

        remainingChapterIds().shouldContainExactly(listOf(11L))
    }

    @Test
    fun `a read in the tombstone's own second gives way to it`() = runTest {
        create()
        insertHistory(chapterId = 11, readAt = 1_700_000_000_900L)

        repository.deleteHistory(listOf(11L), actionTimeSeconds = 1_700_000_000L)

        remainingChapterIds().shouldBeEmpty()
    }

    @Test
    fun `a tombstone without an action time deletes unconditionally`() = runTest {
        create()
        insertHistory(chapterId = 11, readAt = 1_700_000_050_000L)

        repository.deleteHistory(listOf(11L), actionTimeSeconds = null)

        remainingChapterIds().shouldBeEmpty()
    }

    @Test
    fun `a row with no read left is deleted by a timed tombstone`() = runTest {
        create()
        insertHistory(chapterId = 11, readAt = null)

        repository.deleteHistory(listOf(11L), actionTimeSeconds = 1_700_000_000L)

        remainingChapterIds().shouldBeEmpty()
    }

    @Test
    fun `export history has one row per read chapter, not one per manga`() = runTest {
        create()
        insertReadChapter(chapterId = 11, readAt = 1_700_000_000_000L, readDuration = 60_000)
        insertReadChapter(chapterId = 12, readAt = 1_700_000_100_000L, readDuration = 30_000)
        insertReadChapter(chapterId = 13, readAt = null, readDuration = 5_000)

        val exported = repository.getAllHistoryForExport()

        exported.map { it.chapterId }.shouldContainExactly(listOf(12L, 11L))
        exported.map { it.readDuration }.shouldContainExactly(listOf(30_000L, 60_000L))
    }

    @Test
    fun `deleting history by chapter ids queues tombstones and keeps the other rows`() = runTest {
        create()
        insertReadChapter(chapterId = 11, readAt = 1_700_000_000_000L, readDuration = 60_000)
        insertReadChapter(chapterId = 12, readAt = 1_700_000_100_000L, readDuration = 30_000)

        repository.deleteHistoryByChapterIds(listOf(11L), removedAtMs = 1_700_000_200_000L)

        remainingChapterIds().shouldContainExactly(listOf(12L))
        repository.getPendingHistoryDeletions().map { it.chapterUrl }.shouldContainExactly(listOf("/m/ch11"))
        repository.getTotalReadDuration() shouldBe 30_000L
    }

    @Test
    fun `deleting no history chapters queues nothing`() = runTest {
        create()
        insertReadChapter(chapterId = 11, readAt = 1_700_000_000_000L, readDuration = 60_000)

        repository.deleteHistoryByChapterIds(emptyList(), removedAtMs = 1_700_000_200_000L)

        remainingChapterIds().shouldContainExactly(listOf(11L))
        repository.getPendingHistoryDeletions().shouldBeEmpty()
    }

    private suspend fun create() {
        db.create()
        db.execute(
            """
            INSERT INTO manga (
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                user_favorite_at, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized
            ) VALUES (1, 1, '/m', 'm', 0, 0, X'7B7D', NULL, '', 0, 0, 0, 0)
            """.trimIndent(),
        )
    }

    private suspend fun insertHistory(chapterId: Long, readAt: Long?) {
        db.execute(
            """
            INSERT INTO chapter (
                id, manga_id, remote_url, remote_name, remote_number, remote_order, remote_memo,
                user_read, user_bookmark, user_last_page_read, state_date_fetch
            ) VALUES ($chapterId, 1, '/m/ch$chapterId', 'ch$chapterId', '1', 1, X'7B7D', 1, 0, 0, 0)
            """.trimIndent(),
        )
        db.execute(
            "INSERT INTO history (manga_id, chapter_id, read_at, read_duration) " +
                "VALUES (1, $chapterId, ${readAt ?: "NULL"}, 0)",
        )
    }

    private suspend fun insertReadChapter(chapterId: Long, readAt: Long?, readDuration: Long) {
        db.execute(
            """
            INSERT INTO chapter (
                id, manga_id, remote_url, remote_name, remote_scanlators, remote_order, remote_memo, remote_language, remote_content_access,
                remote_stats, remote_has_music, user_read, user_bookmark, user_last_page_read, state_date_fetch
            ) VALUES ($chapterId, 1, '/m/ch$chapterId', 'ch$chapterId', '[]', 0, X'7B7D', 'en', 0, '{}', 0, 1, 0, 0, 0)
            """.trimIndent(),
        )
        db.execute(
            "INSERT INTO history (manga_id, chapter_id, read_at, read_duration) " +
                "VALUES (1, $chapterId, ${readAt ?: "NULL"}, $readDuration)",
        )
    }

    private suspend fun remainingChapterIds(): List<Long> =
        db.database.historyQueries
            .getHistoryByMangaId(1L) { _, chapterId, _, _ -> chapterId }
            .awaitAsList()
}
