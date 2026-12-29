package tachiyomi.data.manga

import app.cash.sqldelight.db.QueryResult
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.data.InMemoryDatabase
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.domain.manga.model.MergeSettings

/**
 * SY-specific file
 */
class MergedChaptersTest {

    private val db = InMemoryDatabase()
    private val chapters = ChapterRepositoryImpl(db.database)
    private val merges = MangaMergeRepositoryImpl(db.database)

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `letter sub-chapters are not deduped into the plain chapter`() = runTest {
        db.create()
        insertMergeAndEntries()
        // Source A has 19 and 19a, source B has 19 and 19b: priority dedupe keeps one 19,
        // but both letter sub-chapters are distinct chapters and must survive.
        insertChapter(id = 21, mangaId = 2, number = "19", scanlator = "A")
        insertChapter(id = 22, mangaId = 2, number = "19a", scanlator = "A")
        insertChapter(id = 31, mangaId = 3, number = "19", scanlator = "B")
        insertChapter(id = 32, mangaId = 3, number = "19b", scanlator = "B")

        val result = chapters.getDedupedMergedChapters(
            mangaId = 1,
            sortMode = MergeSettings.CHAPTER_SORT_PRIORITY,
            applyScanlatorFilter = false,
        )

        result.map { it.id } shouldContainExactlyInAnyOrder listOf(21L, 22L, 32L)
    }

    @Test
    fun `the merged scanlator filter reads the exclusion stored on the merged entry`() = runTest {
        db.create()
        insertMergeAndEntries()
        insertChapter(id = 21, mangaId = 2, number = "19", scanlator = "A")
        insertChapter(id = 31, mangaId = 3, number = "20", scanlator = "B")
        // The dialog on the merged entry writes the exclusion against the merge id (1).
        db.execute("INSERT INTO excluded_scanlator (manga_id, scanlator) VALUES (1, 'B')")

        val result = chapters.getDedupedMergedChapters(
            mangaId = 1,
            sortMode = MergeSettings.CHAPTER_SORT_NONE,
            applyScanlatorFilter = true,
        )

        result.map { it.id } shouldContainExactlyInAnyOrder listOf(21L)
    }

    @Test
    fun `a constituent exclusion does not leak into the merged list`() = runTest {
        db.create()
        insertMergeAndEntries()
        insertChapter(id = 21, mangaId = 2, number = "19", scanlator = "A")
        insertChapter(id = 31, mangaId = 3, number = "20", scanlator = "B")
        db.execute("INSERT INTO excluded_scanlator (manga_id, scanlator) VALUES (3, 'B')")

        val result = chapters.getDedupedMergedChapters(
            mangaId = 1,
            sortMode = MergeSettings.CHAPTER_SORT_NONE,
            applyScanlatorFilter = true,
        )

        result.map { it.id } shouldContainExactlyInAnyOrder listOf(21L, 31L)
    }

    @Test
    fun `read state inheritance does not mark the plain chapter for a letter sub-chapter`() = runTest {
        db.create()
        insertMergeAndEntries()
        insertChapter(id = 21, mangaId = 2, number = "19a", scanlator = "A", read = true)
        insertChapter(id = 31, mangaId = 3, number = "19", scanlator = "B", read = false)
        insertChapter(id = 32, mangaId = 3, number = "19a", scanlator = "B", read = false)
        db.execute(
            "INSERT INTO history (manga_id, chapter_id, read_at, read_duration) VALUES (2, 21, 1700000000000, 0)",
        )

        merges.inheritMergeReadState(mergeId = 1)

        readFlags() shouldBe mapOf(21L to true, 31L to false, 32L to true)
    }

    private suspend fun insertMergeAndEntries() {
        db.execute(
            """
            INSERT INTO manga (
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                remote_alt_titles, remote_external_links, remote_extra_info, remote_trackers, remote_stats,
                user_notes, user_reader_flags, user_chapter_flags, state_chapter_fetch_interval,
                state_initialized, state_last_modified_at
            ) VALUES
                (1, 1, '/merge', 'm', 0, 0, X'7B7D', '[]', '[]', '[]', '{}', '{}', '', 0, 0, 0, 0, 0),
                (2, 1, '/a', 'a', 0, 0, X'7B7D', '[]', '[]', '[]', '{}', '{}', '', 0, 0, 0, 0, 0),
                (3, 1, '/b', 'b', 0, 0, X'7B7D', '[]', '[]', '[]', '{}', '{}', '', 0, 0, 0, 0, 0)
            """.trimIndent(),
        )
        db.execute("INSERT INTO merge (manga_id, chapter_sort_mode, copy_read_state) VALUES (1, 2, 1)")
        db.execute("INSERT INTO merged_entry (merge_id, manga_id, chapter_priority) VALUES (1, 2, 0)")
        db.execute("INSERT INTO merged_entry (merge_id, manga_id, chapter_priority) VALUES (1, 3, 1)")
    }

    private suspend fun insertChapter(
        id: Long,
        mangaId: Long,
        number: String,
        scanlator: String,
        read: Boolean = false,
    ) {
        db.execute(
            """
            INSERT INTO chapter (
                id, manga_id, remote_url, remote_name, remote_scanlators, remote_number, remote_order,
                remote_memo, remote_content_access, remote_stats, remote_has_music,
                user_read, user_bookmark, user_last_page_read, state_date_fetch
            ) VALUES (
                $id, $mangaId, '/m$id', 'ch$number', '["$scanlator"]', '$number', $id,
                X'7B7D', 0, '{}', 0, ${if (read) 1 else 0}, 0, 0, 0
            )
            """.trimIndent(),
        )
    }

    private fun readFlags(): Map<Long, Boolean> =
        db.driver.executeQuery(
            null,
            "SELECT id, user_read FROM chapter ORDER BY id",
            { cursor ->
                val flags = mutableMapOf<Long, Boolean>()
                while (cursor.next().value) flags[cursor.getLong(0)!!] = cursor.getLong(1) == 1L
                QueryResult.Value(flags)
            },
            0,
        ).value
}
