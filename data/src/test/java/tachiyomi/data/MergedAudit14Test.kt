package tachiyomi.data

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.data.backup.RestoreRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.manga.MangaMergeRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.data.updates.UpdatesRepositoryImpl
import tachiyomi.domain.backup.model.RestoredManga
import tachiyomi.domain.backup.model.RestoredMergedEntry
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import kotlin.time.Instant

/**
 * SY-specific file
 */
class MergedAudit14Test {

    private val db = InMemoryDatabase()

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `updates row for a merged chapter names its constituent`() = runTest {
        db.create()
        insertMergedCluster()

        val updates = UpdatesRepositoryImpl(db.database, db.driver)
            .subscribeAll(
                after = Instant.fromEpochMilliseconds(0),
                limit = 500,
                unread = null,
                started = null,
                bookmarked = null,
                hideExcludedScanlators = false,
                includedCategories = emptyList(),
                excludedCategories = emptyList(),
            )
            .first()

        val merged = updates.single { it.mangaId == MERGE_ID }
        merged.sourceId shouldBe MERGED_SOURCE_ID
        merged.chapterMangaId shouldBe CONSTITUENT_ID
        merged.chapterSourceId shouldBe CONSTITUENT_SOURCE_ID
        merged.chapterOgMangaTitle shouldBe "Constituent Title"
    }

    @Test
    fun `backup merged selection includes a non-favorite constituent`() = runTest {
        db.create()
        insertMergedCluster()

        // BackupCreator adds this list to the favorites, so every constituent
        // is written to the backup even when it is not a favorite itself.
        val selected = MangaMergeRepositoryImpl(db.database).getMergedManga()

        selected.map { it.id } shouldContainExactly listOf(CONSTITUENT_ID)
        selected.single().favorite shouldBe false
    }

    @Test
    fun `restore reports a merged reference that is not in the backup`() = runTest {
        db.create()
        val restoreRepository = RestoreRepositoryImpl(
            database = db.database,
            mangaRepository = MangaRepositoryImpl(db.database, db.driver),
            chapterRepository = ChapterRepositoryImpl(db.database),
            trackRepository = TrackRepositoryImpl(db.database),
            mangaMergeRepository = MangaMergeRepositoryImpl(db.database),
        )
        val entry = RestoredManga(
            manga = Manga.create().copy(
                source = MERGED_SOURCE_ID,
                url = "/merge",
                ogTitle = "Merged Title",
                favoriteAt = Instant.fromEpochSeconds(1_000),
            ),
            chapters = emptyList(),
            categoryIds = emptyList(),
            history = emptyList(),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
            mergedEntries = listOf(
                RestoredMergedEntry(
                    mangaUrl = "/missing",
                    mangaSourceId = CONSTITUENT_SOURCE_ID,
                    fetchChapterUpdates = true,
                    downloadChapters = true,
                    chapterPriority = 0,
                ),
            ),
        )

        val warnings = restoreRepository.restoreManga(listOf(entry), isSync = false) {
            MangaUpdate(it.id) {}
        }

        warnings.size shouldBe 1
        warnings.single() shouldContain "/missing"
    }

    @Test
    fun `restore of a present merged reference reports nothing`() = runTest {
        db.create()
        val restoreRepository = RestoreRepositoryImpl(
            database = db.database,
            mangaRepository = MangaRepositoryImpl(db.database, db.driver),
            chapterRepository = ChapterRepositoryImpl(db.database),
            trackRepository = TrackRepositoryImpl(db.database),
            mangaMergeRepository = MangaMergeRepositoryImpl(db.database),
        )
        fun entry(source: Long, url: String, title: String, refs: List<RestoredMergedEntry>) = RestoredManga(
            manga = Manga.create().copy(
                source = source,
                url = url,
                ogTitle = title,
                favoriteAt = Instant.fromEpochSeconds(1_000),
            ),
            chapters = emptyList(),
            categoryIds = emptyList(),
            history = emptyList(),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
            mergedEntries = refs,
        )

        val warnings = restoreRepository.restoreManga(
            listOf(
                entry(CONSTITUENT_SOURCE_ID, "/constituent", "Constituent Title", emptyList()),
                entry(
                    MERGED_SOURCE_ID,
                    "/merge",
                    "Merged Title",
                    listOf(
                        RestoredMergedEntry(
                            mangaUrl = "/constituent",
                            mangaSourceId = CONSTITUENT_SOURCE_ID,
                            fetchChapterUpdates = true,
                            downloadChapters = true,
                            chapterPriority = 0,
                        ),
                    ),
                ),
            ),
            isSync = false,
        ) { MangaUpdate(it.id) {} }

        warnings.shouldBeEmpty()
    }

    private suspend fun insertMergedCluster() {
        // Parent merged entry is a favorite; the constituent is not.
        insertManga(MERGE_ID, MERGED_SOURCE_ID, "/merge", "Merged Title", favoriteAt = 1_000)
        insertManga(CONSTITUENT_ID, CONSTITUENT_SOURCE_ID, "/constituent", "Constituent Title", favoriteAt = null)
        db.execute("INSERT INTO merge (manga_id, chapter_sort_mode, copy_read_state) VALUES ($MERGE_ID, 0, 0)")
        db.execute("INSERT INTO merged_entry (merge_id, manga_id) VALUES ($MERGE_ID, $CONSTITUENT_ID)")
        db.execute(
            """
            INSERT INTO chapter (
                id, manga_id, remote_url, remote_name, remote_scanlators, remote_number, remote_date_upload,
                remote_order, remote_memo, remote_content_access, remote_stats, remote_has_music,
                user_read, user_bookmark, user_last_page_read, state_date_fetch
            ) VALUES (
                21, $CONSTITUENT_ID, '/constituent/ch1', 'Chapter 1', '[]', '1', 2000,
                1, X'7B7D', 0, '{}', 0,
                0, 0, 0, 3000
            )
            """.trimIndent(),
        )
    }

    private suspend fun insertManga(id: Long, sourceId: Long, url: String, title: String, favoriteAt: Long?) {
        db.execute(
            """
            INSERT INTO manga (
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                remote_alt_titles, remote_external_links, remote_extra_info, remote_trackers, remote_stats,
                user_favorite_at, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized
            ) VALUES (
                $id, $sourceId, '$url', '$title', 0, 0, X'7B7D',
                '[]', '[]', '[]', '{}', '{}',
                ${favoriteAt?.toString() ?: "NULL"}, '', 0, 0,
                0, 1
            )
            """.trimIndent(),
        )
    }

    private companion object {
        const val MERGE_ID = 1L
        const val CONSTITUENT_ID = 2L
        const val CONSTITUENT_SOURCE_ID = 42L
        const val MERGED_SOURCE_ID = 6969L
    }
}
