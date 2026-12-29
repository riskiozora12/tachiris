package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.data.InMemoryDatabase

class MangaSyncQueriesTest {

    private val db = InMemoryDatabase()
    private val database = db.database
    private val repository = MangaRepositoryImpl(db.database, db.driver)

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `removing a manga from the library bumps its version`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)

        setInLibrary(id = 1, inLibrary = false)

        versionOf(1) shouldBe 1
    }

    @Test
    fun `adding a manga to the library bumps its version`() = runTest {
        create()
        insertManga(id = 1, inLibrary = false)

        setInLibrary(id = 1, inLibrary = true)

        versionOf(1) shouldBe 1
    }

    @Test
    fun `a library removal rides the delta upload`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        insertManga(id = 2, inLibrary = true)

        setInLibrary(id = 1, inLibrary = false)

        database.mangaQueries.getMangasModifiedSince(false, 1, MangaMapper::mapManga).awaitAsList()
            .map { it.id to it.favorite } shouldContainExactly listOf(1L to false)
    }

    @Test
    fun `a library removal rides the full upload`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        insertManga(id = 2, inLibrary = true)

        setInLibrary(id = 1, inLibrary = false)

        database.mangaQueries.getMangasToSync(0, false, MangaMapper::mapManga).awaitAsList()
            .map { it.id to it.favorite } shouldContainExactly listOf(1L to false, 2L to true)
    }

    @Test
    fun `a removal older than the last push is not uploaded again`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        setInLibrary(id = 1, inLibrary = false)

        val afterRemoval = Long.MAX_VALUE

        database.mangaQueries.getMangasToSync(afterRemoval, false, MangaMapper::mapManga).awaitAsList().shouldBeEmpty()
    }

    @Test
    fun `a removal applied by sync is not uploaded back`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)

        db.execute("UPDATE manga SET user_favorite_at = NULL, state_is_syncing = 1 WHERE id = 1")
        db.execute("UPDATE manga SET state_is_syncing = 0 WHERE id = 1")

        database.mangaQueries.getMangasToSync(0, false, MangaMapper::mapManga).awaitAsList().shouldBeEmpty()
    }

    @Test
    fun `a manga never in the library is not uploaded`() = runTest {
        create()
        insertManga(id = 1, inLibrary = false)

        db.execute("UPDATE manga SET remote_description = 'new' WHERE id = 1")

        database.mangaQueries.getMangasToSync(0, false, MangaMapper::mapManga).awaitAsList().shouldBeEmpty()
        database.mangaQueries.getMangasModifiedSince(false, 0, MangaMapper::mapManga).awaitAsList().shouldBeEmpty()
    }

    @Test
    fun `read entries outside the library sync only when the option is on`() = runTest {
        create()
        insertManga(id = 1, inLibrary = false)
        insertManga(id = 2, inLibrary = false)
        insertManga(id = 3, inLibrary = true)
        // 1 was read, 2 was only opened in the catalogue, 3 is a plain library entry
        insertChapter(id = 11, mangaId = 1, read = true, lastModifiedAt = 200)
        insertChapter(id = 12, mangaId = 2, read = false, lastModifiedAt = 200)

        repository.getMangasToSync(removedSince = 0, includeReadEntries = false).map { it.id }
            .shouldContainExactly(3L)
        repository.getMangasToSync(removedSince = 0, includeReadEntries = true).map { it.id }
            .shouldContainExactly(1L, 3L)
        repository.getMangasModifiedSince(since = 100, includeReadEntries = false).shouldBeEmpty()
        repository.getMangasModifiedSince(since = 100, includeReadEntries = true).map { it.id }
            .shouldContainExactly(1L)
        repository.getMangasModifiedSince(since = 300, includeReadEntries = true).shouldBeEmpty()
    }

    @Test
    fun `raising the versions of categorized manga puts exactly those in the next delta`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        insertManga(id = 2, inLibrary = true)
        db.execute("INSERT INTO category (name, `order`, flags) VALUES ('A', 0, 0)")
        db.execute("INSERT INTO manga_category (manga_id, category_id) VALUES (1, (SELECT id FROM category WHERE name = 'A'))")
        val categorizedAt = versionOf(1)
        db.execute("UPDATE manga SET state_is_syncing = 1")
        db.execute("UPDATE manga SET state_last_modified_at = 100")
        db.execute("UPDATE manga SET state_is_syncing = 0")
        repository.getMangasModifiedSince(since = 101).shouldBeEmpty()

        repository.raiseVersions(categorized = true, tracked = false, customized = false)

        versionOf(1) shouldBe categorizedAt + 1
        versionOf(2) shouldBe 0
        repository.getMangasModifiedSince(since = 101).map { it.id }.shouldContainExactly(1L)
    }

    @Test
    fun `raising the versions of tracked and customized manga leaves the others alone`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        insertManga(id = 2, inLibrary = true)
        insertManga(id = 3, inLibrary = true)
        db.execute("UPDATE manga SET state_is_syncing = 1 WHERE id = 1")
        db.execute(
            """
            INSERT INTO manga_track (
                manga_id, tracker_id, remote_id, remote_url, title, last_chapter_read, total_chapters, status, score,
                start_date, finish_date, private
            ) VALUES (1, 1, 7, '', 't', 0, 0, 0, 0, 0, 0, 0)
            """.trimIndent(),
        )
        db.execute("UPDATE manga SET state_is_syncing = 0 WHERE id = 1")
        db.execute("UPDATE manga SET user_title = 'Mine' WHERE id = 2")
        // The user_title edit itself already raised manga 2's version via
        // the sync trigger; raiseVersions must add exactly one more to the
        // tracked and customized manga and leave the rest alone.
        val before = listOf(versionOf(1), versionOf(2), versionOf(3))

        repository.raiseVersions(categorized = false, tracked = true, customized = true)

        listOf(versionOf(1), versionOf(2), versionOf(3)) shouldBe
            listOf(before[0] + 1, before[1] + 1, before[2])
    }

    @Test
    fun `raising no versions changes nothing`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        db.execute("UPDATE manga SET user_title = 'Mine' WHERE id = 1")
        val before = versionOf(1)

        repository.raiseVersions(categorized = false, tracked = false, customized = false)

        versionOf(1) shouldBe before
    }

    @Test
    fun `unbinding a tracker unexcluding and unmerging bump the manga version`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        insertManga(id = 2, inLibrary = false)
        db.execute(
            """
            INSERT INTO manga_track (
                manga_id, tracker_id, remote_id, remote_url, title, last_chapter_read, total_chapters,
                status, score, start_date, finish_date, private
            ) VALUES (1, 1, 7, '', 't', 0, 0, 0, 0, 0, 0, 0)
            """.trimIndent(),
        )
        db.execute("INSERT INTO excluded_scanlator (manga_id, scanlator) VALUES (1, 'Group A')")
        db.execute("INSERT INTO merge (manga_id) VALUES (1)")
        db.execute("INSERT INTO merged_entry (merge_id, manga_id) VALUES (1, 2)")
        val bound = versionOf(1)

        db.execute("DELETE FROM manga_track WHERE manga_id = 1")
        db.execute("DELETE FROM excluded_scanlator WHERE manga_id = 1")
        db.execute("DELETE FROM merged_entry WHERE merge_id = 1")

        versionOf(1) shouldBe bound + 3
    }

    @Test
    fun `sync-applied part deletions do not bump the manga version back`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        db.execute("INSERT INTO excluded_scanlator (manga_id, scanlator) VALUES (1, 'Group A')")
        db.execute("UPDATE manga SET state_is_syncing = 1 WHERE id = 1")
        val before = versionOf(1)

        db.execute("DELETE FROM excluded_scanlator WHERE manga_id = 1")

        versionOf(1) shouldBe before
    }

    @Test
    fun `assigning a manga touches the category edit time`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        db.execute("INSERT INTO category (name, `order`, flags, state_last_modified_at) VALUES ('A', 0, 0, 100)")
        val categoryId = db.database.categoryQueries.getCategories().awaitAsList().single { it.name == "A" }.id

        db.execute("INSERT INTO manga_category (manga_id, category_id) VALUES (1, $categoryId)")

        val touched = db.database.categoryQueries.getCategories().awaitAsList().single { it.name == "A" }
        (touched.state_last_modified_at > 100) shouldBe true
    }

    @Test
    fun `tracking excluded and merged changes ride the delta and bump the version`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        insertManga(id = 2, inLibrary = true)
        insertManga(id = 3, inLibrary = true)
        insertManga(id = 4, inLibrary = true)
        ageAll()
        repository.getMangasModifiedSince(since = 101).shouldBeEmpty()

        db.execute(
            "INSERT INTO manga_track (manga_id, tracker_id, remote_id, remote_url, title, last_chapter_read, " +
                "total_chapters, status, score, private) VALUES (1, 1, 7, '', 't', 0, 0, 0, 0, 0)",
        )
        db.execute("INSERT INTO excluded_scanlator (manga_id, scanlator) VALUES (2, 'bad')")
        db.execute("INSERT INTO merge (manga_id) VALUES (3)")
        db.execute("INSERT INTO merged_entry (merge_id, manga_id) VALUES (3, 4)")

        repository.getMangasModifiedSince(since = 101).map { it.id }.sorted() shouldBe listOf(1L, 2L, 3L)
        listOf(versionOf(1), versionOf(2), versionOf(3), versionOf(4)) shouldBe listOf(1L, 1L, 2L, 0L)
    }

    @Test
    fun `editing and deleting tracking excluded and merged rows bump the version again`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        insertManga(id = 2, inLibrary = true)
        db.execute(
            "INSERT INTO manga_track (manga_id, tracker_id, remote_id, remote_url, title, last_chapter_read, " +
                "total_chapters, status, score, private) VALUES (1, 1, 7, '', 't', 0, 0, 0, 0, 0)",
        )
        db.execute("INSERT INTO excluded_scanlator (manga_id, scanlator) VALUES (1, 'bad')")
        db.execute("INSERT INTO merge (manga_id) VALUES (1)")
        db.execute("INSERT INTO merged_entry (merge_id, manga_id) VALUES (1, 2)")
        val afterInsert = versionOf(1)

        db.execute("UPDATE manga_track SET score = 9 WHERE manga_id = 1")
        db.execute("DELETE FROM excluded_scanlator WHERE manga_id = 1")
        db.execute("UPDATE merged_entry SET chapter_priority = 5 WHERE merge_id = 1")
        db.execute("DELETE FROM merged_entry WHERE merge_id = 1")
        db.execute("DELETE FROM manga_track WHERE manga_id = 1")
        db.execute("DELETE FROM merge WHERE manga_id = 1")

        versionOf(1) shouldBe afterInsert + 6
    }

    @Test
    fun `side table changes applied by sync do not echo back`() = runTest {
        create()
        insertManga(id = 1, inLibrary = true)
        ageAll()
        db.execute("UPDATE manga SET state_is_syncing = 1 WHERE id = 1")

        db.execute(
            "INSERT INTO manga_track (manga_id, tracker_id, remote_id, remote_url, title, last_chapter_read, " +
                "total_chapters, status, score, private) VALUES (1, 1, 7, '', 't', 0, 0, 0, 0, 0)",
        )
        db.execute("INSERT INTO excluded_scanlator (manga_id, scanlator) VALUES (1, 'bad')")
        db.execute("INSERT INTO merge (manga_id) VALUES (1)")
        db.execute("UPDATE manga SET state_is_syncing = 0 WHERE id = 1")

        versionOf(1) shouldBe 0
        repository.getMangasModifiedSince(since = 101).shouldBeEmpty()
    }

    private suspend fun ageAll() {
        db.execute("UPDATE manga SET state_is_syncing = 1")
        db.execute("UPDATE manga SET state_last_modified_at = 100")
        db.execute("UPDATE manga SET state_is_syncing = 0")
    }

    private suspend fun create() {
        db.create()
    }

    private suspend fun insertManga(id: Long, inLibrary: Boolean) {
        val favoriteAt = if (inLibrary) "1000" else "NULL"
        db.execute(
            """
            INSERT INTO manga (
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                user_favorite_at, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized
            ) VALUES ($id, 1, '/m$id', 'm$id', 0, 0, X'7B7D', $favoriteAt, '', 0, 0, 0, 0)
            """.trimIndent(),
        )
    }

    private suspend fun insertChapter(id: Long, mangaId: Long, read: Boolean, lastModifiedAt: Long) {
        db.execute(
            """
            INSERT INTO chapter (
                id, manga_id, remote_url, remote_name, remote_scanlators, remote_order, remote_memo, remote_language, remote_content_access,
                remote_stats, remote_has_music, user_read, user_bookmark, user_last_page_read, state_date_fetch,
                state_last_modified_at
            ) VALUES ($id, $mangaId, '/c$id', 'c$id', '[]', 0, X'7B7D', 'en', 0, '{}', 0, ${if (read) 1 else 0}, 0, 0, 0, $lastModifiedAt)
            """.trimIndent(),
        )
    }

    private suspend fun setInLibrary(id: Long, inLibrary: Boolean) {
        val favoriteAt = if (inLibrary) "2000" else "NULL"
        db.execute("UPDATE manga SET user_favorite_at = $favoriteAt WHERE id = $id")
    }

    private suspend fun versionOf(id: Long): Long {
        return database.mangaQueries.getMangaById(id, MangaMapper::mapManga).awaitAsOne().version
    }
}
