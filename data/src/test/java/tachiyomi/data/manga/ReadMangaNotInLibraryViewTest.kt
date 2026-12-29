package tachiyomi.data.manga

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
class ReadMangaNotInLibraryViewTest {

    private val db = InMemoryDatabase()
    private val repository = MangaRepositoryImpl(db.database, db.driver)

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `read manga outside the library is returned with its counts`() = runTest {
        db.create()
        insertManga(id = 1, favorite = false, readChapters = 2, totalChapters = 3)

        val result = repository.getReadMangaNotInLibraryView()

        result.map { it.id }.shouldContainExactly(1L)
        result.single().readCount shouldBe 2L
        result.single().totalChapters shouldBe 3L
    }

    @Test
    fun `favorite and unread manga outside the library are not returned`() = runTest {
        db.create()
        insertManga(id = 1, favorite = true, readChapters = 1, totalChapters = 1)
        insertManga(id = 2, favorite = false, readChapters = 0, totalChapters = 1)
        insertManga(id = 3, favorite = false, readChapters = 0, totalChapters = 0)

        repository.getReadMangaNotInLibraryView().shouldBeEmpty()
    }

    private suspend fun insertManga(
        id: Long,
        favorite: Boolean,
        readChapters: Int,
        totalChapters: Int,
    ) {
        db.execute(
            """
            INSERT INTO manga (
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                user_favorite_at, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized, state_last_modified_at
            ) VALUES (
                $id, 1, '/m$id', 'm$id', 0, 0, X'7B7D', ${if (favorite) "1" else "NULL"}, '', 0, 0, 0, 0, 0
            )
            """.trimIndent(),
        )
        for (chapter in 1..totalChapters) {
            val chapterId = id * 100 + chapter
            db.execute(
                """
                INSERT INTO chapter (
                    id, manga_id, remote_url, remote_name, remote_chapter_number, remote_order, remote_memo,
                    user_read, user_bookmark, user_last_page_read, state_date_fetch
                ) VALUES (
                    $chapterId, $id, '/m$id/ch$chapter', 'ch$chapter', $chapter.0, $chapter, X'7B7D',
                    ${if (chapter <= readChapters) 1 else 0}, 0, 0, 0
                )
                """.trimIndent(),
            )
        }
    }
}
