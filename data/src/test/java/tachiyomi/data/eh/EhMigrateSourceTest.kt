package tachiyomi.data.eh

import app.cash.sqldelight.db.QueryResult
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.data.InMemoryDatabase

/**
 * SY-specific file
 *
 * P16-501 failure case: the same URL already existing under the new source
 * used to abort the whole UPDATE on UNIQUE(source_id, remote_url), so the
 * app migration failed and was retried on every launch forever.
 */
class EhMigrateSourceTest {

    private val db = InMemoryDatabase()
    private val repository = EhRepositoryImpl(db.database)

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `migrateSource moves non-conflicting rows and keeps conflicting ones`() = runTest {
        db.create()
        insertManga(id = 1, sourceId = OLD, url = "/g/1")
        insertManga(id = 2, sourceId = NEW, url = "/g/1")
        insertManga(id = 3, sourceId = OLD, url = "/g/2")

        // Previously threw UNIQUE constraint failed and moved zero rows.
        repository.migrateSource(newId = NEW, oldId = OLD)

        sourceIdsById() shouldBe mapOf(1L to OLD, 2L to NEW, 3L to NEW)

        // Idempotent: a retry (next launch) is a no-op, not another failure.
        repository.migrateSource(newId = NEW, oldId = OLD)
        sourceIdsById() shouldBe mapOf(1L to OLD, 2L to NEW, 3L to NEW)
    }

    @Test
    fun `migrateAllNhentaiToOtherLang skips conflicts and non-favorites`() = runTest {
        db.create()
        insertManga(id = 1, sourceId = OLD, url = "/g/1", favorite = true)
        insertManga(id = 2, sourceId = NEW, url = "/g/1", favorite = true)
        insertManga(id = 3, sourceId = OLD, url = "/g/2", favorite = true)
        insertManga(id = 4, sourceId = OLD, url = "/g/3", favorite = false)

        repository.migrateAllNhentaiToOtherLang(otherId = NEW, sources = setOf(OLD))

        sourceIdsById() shouldBe mapOf(1L to OLD, 2L to NEW, 3L to NEW, 4L to OLD)
    }

    private suspend fun insertManga(id: Long, sourceId: Long, url: String, favorite: Boolean = false) {
        db.execute(
            """
            INSERT INTO manga (
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                user_favorite_at, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized, state_last_modified_at
            ) VALUES (
                $id, $sourceId, '$url', 'm', 0, 0, X'7B7D', ${if (favorite) "1" else "NULL"}, '', 0, 0, 0, 0, 0
            )
            """.trimIndent(),
        )
    }

    private fun sourceIdsById(): Map<Long, Long> =
        db.driver.executeQuery(null, "SELECT id, source_id FROM manga ORDER BY id", { cursor ->
            val rows = mutableMapOf<Long, Long>()
            while (cursor.next().value) {
                rows[cursor.getLong(0)!!] = cursor.getLong(1)!!
            }
            QueryResult.Value(rows)
        }, 0).value

    private companion object {
        const val OLD = 6907L
        const val NEW = 999L
    }
}
