package tachiyomi.data.backup

import app.cash.sqldelight.async.coroutines.awaitAsList
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.data.InMemoryDatabase
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.manga.MangaMergeRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.backup.model.RestoredHistory
import tachiyomi.domain.backup.model.RestoredManga
import tachiyomi.domain.backup.model.RestoredMergedEntry
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.track.model.Track
import kotlin.time.Instant

class RestoreRepositorySyncTest {

    private val db = InMemoryDatabase()
    private val mangaRepository = MangaRepositoryImpl(db.database, db.driver)
    private val chapterRepository = ChapterRepositoryImpl(db.database)
    private val restoreRepository = RestoreRepositoryImpl(
        database = db.database,
        mangaRepository = mangaRepository,
        chapterRepository = chapterRepository,
        trackRepository = TrackRepositoryImpl(db.database),
        mangaMergeRepository = MangaMergeRepositoryImpl(db.database),
    )

    @BeforeEach
    fun create() = runTest {
        db.create()
    }

    @AfterEach
    fun close() {
        db.close()
    }

    @Test
    fun `a sync restore takes a library removal from the server`() = runTest {
        restore(isSync = false, manga(inLibrary = true, version = 3))

        restore(isSync = true, manga(inLibrary = false, version = 4))

        val local = localManga()
        local.favorite shouldBe false
        local.version shouldBe 4
        mangaRepository.getMangasToSync(removedSince = 0).shouldBeEmpty()
    }

    @Test
    fun `a sync restore takes a library add from the server`() = runTest {
        restore(isSync = false, manga(inLibrary = false, version = 3))

        restore(isSync = true, manga(inLibrary = true, version = 4))

        localManga().favorite shouldBe true
    }

    @Test
    fun `a sync restore keeps a manga changed locally after the upload`() = runTest {
        restore(isSync = false, manga(inLibrary = false, version = 5))

        restore(isSync = true, manga(inLibrary = true, version = 4))

        val local = localManga()
        local.favorite shouldBe false
        local.version shouldBe 5
    }

    @Test
    fun `a file restore never removes a library entry`() = runTest {
        restore(isSync = false, manga(inLibrary = true, version = 3))

        restore(isSync = false, manga(inLibrary = false, version = 4))

        localManga().favorite shouldBe true
    }

    @Test
    fun `a sync restore takes an unread chapter and a lower page from the server`() = runTest {
        restore(isSync = false, manga(inLibrary = true, version = 1), chapter(read = true, lastPageRead = 10, version = 2))

        restore(isSync = true, manga(inLibrary = true, version = 1), chapter(read = false, lastPageRead = 3, version = 3))

        val local = localChapter()
        local.read shouldBe false
        local.lastPageRead shouldBe 3
        local.version shouldBe 3
    }

    @Test
    fun `a sync restore keeps a chapter changed locally after the upload`() = runTest {
        restore(isSync = false, manga(inLibrary = true, version = 1), chapter(read = true, lastPageRead = 10, version = 4))

        restore(isSync = true, manga(inLibrary = true, version = 1), chapter(read = false, lastPageRead = 0, version = 3))

        val local = localChapter()
        local.read shouldBe true
        local.lastPageRead shouldBe 10
        local.version shouldBe 4
    }

    @Test
    fun `a file restore never unreads a chapter`() = runTest {
        restore(isSync = false, manga(inLibrary = true, version = 1), chapter(read = true, lastPageRead = 10, version = 2))

        restore(isSync = false, manga(inLibrary = true, version = 1), chapter(read = false, lastPageRead = 3, version = 3))

        val local = localChapter()
        local.read shouldBe true
        local.lastPageRead shouldBe 10
    }

    @Test
    fun `a file restore adds a backed up manga with its chapters and reading history`() = runTest {
        val readAt = Instant.fromEpochMilliseconds(1_700_000_000_000)

        restoreRepository.restoreManga(
            listOf(entry(manga(inLibrary = true, version = 0), chapter(read = true, lastPageRead = 4, version = 0), readAt = readAt)),
            isSync = false,
        ) { MangaUpdate(it.id) {} }

        localManga().favorite shouldBe true
        localChapter().read shouldBe true
        localChapter().lastPageRead shouldBe 4
        lastReadAt() shouldBe readAt
        mangaRepository.getMangasToSync(removedSince = 0).map { it.url } shouldBe listOf(URL)
    }

    @Test
    fun `a file restore keeps the latest reading history`() = runTest {
        val local = Instant.fromEpochMilliseconds(2_000_000)
        val backedUp = Instant.fromEpochMilliseconds(1_000_000)
        val c1 = chapter(read = true, lastPageRead = 1, version = 1)
        restoreRepository.restoreManga(listOf(entry(manga(inLibrary = true, version = 1), c1, readAt = local)), isSync = false) {
            MangaUpdate(it.id) {}
        }

        restoreRepository.restoreManga(listOf(entry(manga(inLibrary = true, version = 1), c1, readAt = backedUp)), isSync = false) {
            MangaUpdate(it.id) {}
        }

        lastReadAt() shouldBe local
    }

    @Test
    fun `a sync restore applies newer reading history`() = runTest {
        val c1 = chapter(read = true, lastPageRead = 1, version = 1)
        restore(isSync = false, manga(inLibrary = true, version = 1), c1)
        val readAt = Instant.fromEpochMilliseconds(3_000_000)

        restoreRepository.restoreManga(listOf(entry(manga(inLibrary = true, version = 1), c1, readAt = readAt)), isSync = true) {
            MangaUpdate(it.id) {}
        }

        lastReadAt() shouldBe readAt
    }

    @Test
    fun `a sync restore removes a manga from every category when the server copy has none`() = runTest {
        val (first, _) = categories("A", "B")
        restoreInto(isSync = false, version = 3, first)

        restoreInto(isSync = true, version = SERVER_VERSION, replacesCategories = true)

        localCategories().shouldBeEmpty()
        localManga().version shouldBe SERVER_VERSION
    }

    @Test
    fun `a sync restore moves a manga to the category of the server copy`() = runTest {
        val (first, second) = categories("A", "B")
        restoreInto(isSync = false, version = 3, first)

        restoreInto(isSync = true, version = SERVER_VERSION, second, replacesCategories = true)

        localCategories() shouldBe listOf(second)
    }

    @Test
    fun `a sync restore adds the second category of the server copy`() = runTest {
        val (first, second) = categories("A", "B")
        restoreInto(isSync = false, version = 3, first)

        restoreInto(isSync = true, version = SERVER_VERSION, first, second, replacesCategories = true)

        localCategories() shouldBe listOf(first, second)
    }

    @Test
    fun `a sync restore that changes the categories does not raise the version of the manga`() = runTest {
        val (first, second) = categories("A", "B")
        restoreInto(isSync = false, version = 3, first, second)

        restoreInto(isSync = true, version = SERVER_VERSION, replacesCategories = true)

        localManga().version shouldBe SERVER_VERSION
    }

    @Test
    fun `a sync restore at the local version keeps the categories when the server copy has none`() = runTest {
        val (first, _) = categories("A", "B")
        restoreInto(isSync = false, version = SERVER_VERSION - 1, first)
        localManga().version shouldBe SERVER_VERSION

        restoreInto(isSync = true, version = SERVER_VERSION, replacesCategories = true)

        localCategories() shouldBe listOf(first)
    }

    @Test
    fun `a sync restore adds a manga the device does not have without categories`() = runTest {
        categories("A", "B")

        restoreInto(isSync = true, version = SERVER_VERSION, replacesCategories = true)

        localCategories().shouldBeEmpty()
    }

    @Test
    fun `a sync restore that says nothing about categories leaves them alone`() = runTest {
        val (first, _) = categories("A", "B")
        restoreInto(isSync = false, version = 3, first)

        restoreInto(isSync = true, version = SERVER_VERSION)

        localCategories() shouldBe listOf(first)
    }

    @Test
    fun `a sync restore keeps the categories of a manga changed locally after the upload`() = runTest {
        val (first, _) = categories("A", "B")
        restoreInto(isSync = false, version = SERVER_VERSION + 1, first)

        restoreInto(isSync = true, version = SERVER_VERSION, replacesCategories = true)

        localCategories() shouldBe listOf(first)
    }

    @Test
    fun `a file restore without categories leaves the categories of a manga alone`() = runTest {
        val (first, _) = categories("A", "B")
        restoreInto(isSync = false, version = 3, first)

        restoreInto(isSync = false, version = SERVER_VERSION)

        localCategories() shouldBe listOf(first)
    }

    @Test
    fun `a file restore replaces the categories of a manga with the backed up ones`() = runTest {
        val (first, second) = categories("A", "B")
        restoreInto(isSync = false, version = 3, first)

        restoreInto(isSync = false, version = SERVER_VERSION, second)

        localCategories() shouldBe listOf(second)
    }

    @Test
    fun `a newer sync copy without tracking excluded or merged deletes them locally`() = runTest {
        seedParts(version = 3)

        restoreParts(isSync = true, version = 4, replaces = true)

        localTrackers().shouldBeEmpty()
        localExcluded().shouldBeEmpty()
        localMergedMangaIds().shouldBeEmpty()
    }

    @Test
    fun `a newer sync copy that does not list the parts whole keeps them`() = runTest {
        seedParts(version = 3)

        restoreParts(isSync = true, version = 4, replaces = false)

        localTrackers() shouldBe listOf(1L)
        localExcluded() shouldBe listOf("Group A")
        localMergedMangaIds() shouldBe listOf(2L)
    }

    @Test
    fun `an older sync copy never deletes tracking excluded or merged by absence`() = runTest {
        seedParts(version = 5)

        restoreParts(isSync = true, version = 4, replaces = true)

        localTrackers() shouldBe listOf(1L)
        localExcluded() shouldBe listOf("Group A")
        localMergedMangaIds() shouldBe listOf(2L)
    }

    @Test
    fun `a file restore never deletes tracking excluded or merged by absence`() = runTest {
        seedParts(version = 3)

        restoreParts(isSync = false, version = 4, replaces = true)

        localTrackers() shouldBe listOf(1L)
        localExcluded() shouldBe listOf("Group A")
        localMergedMangaIds() shouldBe listOf(2L)
    }

    @Test
    fun `a newer sync copy keeps the parts it still lists and drops the rest`() = runTest {
        seedParts(version = 3)
        db.execute(
            """
            INSERT INTO manga_track (
                manga_id, tracker_id, remote_id, remote_url, title, last_chapter_read, total_chapters,
                status, score, start_date, finish_date, private
            ) VALUES (${localManga().id}, 2, 8, '', 't2', 0, 0, 0, 0, 0, 0, 0)
            """.trimIndent(),
        )
        // the insert trigger bumped the manga version; pin it back to the seeded 3
        db.execute("UPDATE manga SET state_version = 3 WHERE remote_url = '$URL'")

        val entry = RestoredManga(
            manga = manga(inLibrary = true, version = 4),
            chapters = emptyList(),
            categoryIds = emptyList(),
            history = emptyList(),
            tracks = listOf(track(trackerId = 2)),
            excludedScanlators = listOf("Group A", "Group B"),
            mergedEntries = listOf(
                RestoredMergedEntry(
                    mangaUrl = "/other",
                    mangaSourceId = SOURCE,
                    fetchChapterUpdates = false,
                    downloadChapters = true,
                    chapterPriority = 5,
                ),
            ),
            replacesTracks = true,
            replacesExcludedScanlators = true,
            replacesMergedEntries = true,
        )
        restoreRepository.restoreManga(listOf(entry), isSync = true) { MangaUpdate(it.id) {} }
        mangaRepository.resetIsSyncing()

        localTrackers() shouldBe listOf(2L)
        localExcluded() shouldBe listOf("Group A", "Group B")
        localMergedMangaIds() shouldBe listOf(2L)
        // the kept merged entry follows the newer copy's settings
        db.database.mergedQueries.selectEntriesByMergeId(localManga().id).awaitAsList().single().chapter_priority shouldBe 5L
    }

    private suspend fun seedParts(version: Long) {
        // the merged member entry the merge points at
        db.execute(
            """
            INSERT INTO manga (
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                user_favorite_at, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized
            ) VALUES (2, $SOURCE, '/other', 'other', 0, 0, X'7B7D', NULL, '', 0, 0, 0, 0)
            """.trimIndent(),
        )
        val entry = RestoredManga(
            manga = manga(inLibrary = true, version = version),
            chapters = emptyList(),
            categoryIds = emptyList(),
            history = emptyList(),
            tracks = listOf(track(trackerId = 1)),
            excludedScanlators = listOf("Group A"),
            mergedEntries = listOf(
                RestoredMergedEntry(
                    mangaUrl = "/other",
                    mangaSourceId = SOURCE,
                    fetchChapterUpdates = true,
                    downloadChapters = true,
                    chapterPriority = 0,
                ),
            ),
        )
        restoreRepository.restoreManga(listOf(entry), isSync = false) { MangaUpdate(it.id) {} }
        mangaRepository.resetIsSyncing()
        // file-restore inserts bump the version through the P11-102 triggers; pin it back
        // so each test starts from the version it names
        db.execute("UPDATE manga SET state_version = $version, state_is_syncing = 0 WHERE remote_url = '$URL'")
    }

    private suspend fun restoreParts(isSync: Boolean, version: Long, replaces: Boolean) {
        val entry = RestoredManga(
            manga = manga(inLibrary = true, version = version),
            chapters = emptyList(),
            categoryIds = emptyList(),
            history = emptyList(),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
            mergedEntries = emptyList(),
            replacesTracks = replaces,
            replacesExcludedScanlators = replaces,
            replacesMergedEntries = replaces,
        )
        restoreRepository.restoreManga(listOf(entry), isSync) { MangaUpdate(it.id) {} }
        mangaRepository.resetIsSyncing()
    }

    private fun track(trackerId: Long) = Track(
        id = 0,
        mangaId = 0,
        trackerId = trackerId,
        remoteId = 7,
        libraryId = null,
        title = "t",
        lastChapterRead = 0.0,
        totalChapters = 0,
        status = 0,
        score = 0.0,
        remoteUrl = "",
        startDate = null,
        finishDate = null,
        private = false,
    )

    private suspend fun localTrackers(): List<Long> =
        db.database.manga_trackQueries.getTracksByMangaId(localManga().id).awaitAsList().map { it.tracker_id }

    private suspend fun localExcluded(): List<String> =
        db.database.excluded_scanlatorQueries.getExcludedScanlatorsByMangaId(localManga().id).awaitAsList()

    private suspend fun localMergedMangaIds(): List<Long> =
        db.database.mergedQueries.selectEntriesByMergeId(localManga().id).awaitAsList().map { it.manga_id }

    private suspend fun categories(vararg names: String): List<Long> {
        names.forEach { db.database.categoryQueries.insert(name = it, flags = 0) }
        return db.database.categoryQueries.getCategories().awaitAsList().filter { it.name in names }.map { it.id }
    }

    private suspend fun localCategories(): List<Long> =
        db.database.categoryQueries.getCategoriesByMangaId(localManga().id).awaitAsList().map { it.id }

    private suspend fun restoreInto(isSync: Boolean, version: Long, vararg categoryIds: Long, replacesCategories: Boolean = false) {
        val entry = RestoredManga(
            manga = manga(inLibrary = true, version = version),
            chapters = emptyList(),
            categoryIds = categoryIds.toList(),
            history = emptyList(),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
            replacesCategories = replacesCategories,
        )
        restoreRepository.restoreManga(listOf(entry), isSync) { MangaUpdate(it.id) {} }
        mangaRepository.resetIsSyncing()
        chapterRepository.resetIsSyncing()
    }

    private fun entry(manga: Manga, chapter: Chapter, readAt: Instant) = RestoredManga(
        manga = manga,
        chapters = listOf(chapter),
        categoryIds = emptyList(),
        history = listOf(RestoredHistory(chapterUrl = chapter.url, readAt = readAt, readDuration = 10)),
        tracks = emptyList(),
        excludedScanlators = emptyList(),
    )

    private suspend fun lastReadAt(): Instant? =
        db.database.historyQueries.getHistoryByMangaId(localManga().id).awaitAsList().single().read_at

    // SY -->
    @Test
    fun `a sync restore lands notes from the server`() = runTest {
        restore(isSync = false, manga(inLibrary = true, version = 3).copy(notes = "local"))
        restore(isSync = true, manga(inLibrary = true, version = 4).copy(notes = "from server"))

        localManga().notes shouldBe "from server"
    }

    @Test
    fun `editing notes bumps the manga version`() = runTest {
        restore(isSync = false, manga(inLibrary = true, version = 3))
        val before = localManga().version

        mangaRepository.update(MangaUpdate(localManga().id) { notes = "edited" })

        localManga().version shouldBe before + 1
    }

    @Test
    fun `adding and updating tracking bumps the manga version`() = runTest {
        restore(isSync = false, manga(inLibrary = true, version = 3))
        val mangaId = localManga().id
        val trackRepository = TrackRepositoryImpl(db.database)
        val track = Track(
            id = -1,
            mangaId = mangaId,
            trackerId = 2,
            remoteId = 10,
            libraryId = null,
            title = "m",
            lastChapterRead = 1.0,
            totalChapters = 0,
            status = 1,
            score = 0.0,
            startDate = null,
            finishDate = null,
            remoteUrl = "",
            private = false,
        )

        trackRepository.upsert(track)
        localManga().version shouldBe 4

        trackRepository.upsert(track.copy(lastChapterRead = 2.0))
        localManga().version shouldBe 5

        // Rewriting the same tracking values is not an edit.
        trackRepository.upsert(track.copy(lastChapterRead = 2.0))
        localManga().version shouldBe 5

        trackRepository.delete(mangaId, 2)
        localManga().version shouldBe 6
    }
    // SY <--

    private suspend fun restore(isSync: Boolean, manga: Manga, vararg chapters: Chapter) {
        val entry = RestoredManga(
            manga = manga,
            chapters = chapters.toList(),
            categoryIds = emptyList(),
            history = emptyList(),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
        )
        restoreRepository.restoreManga(listOf(entry), isSync) { MangaUpdate(it.id) {} }
        mangaRepository.resetIsSyncing()
        chapterRepository.resetIsSyncing()
    }

    private suspend fun localManga(): Manga = requireNotNull(mangaRepository.getMangaByUrlAndSourceId(URL, SOURCE))

    private suspend fun localChapter(): Chapter = chapterRepository.getChapterByMangaId(localManga().id).single()

    private fun manga(inLibrary: Boolean, version: Long) = Manga.create().copy(
        source = SOURCE,
        url = URL,
        ogTitle = "m",
        favoriteAt = Instant.fromEpochSeconds(1_000).takeIf { inLibrary },
        version = version,
    )

    private fun chapter(read: Boolean, lastPageRead: Int, version: Long) = Chapter.create().copy(
        url = "/c1",
        name = "c1",
        read = read,
        lastPageRead = lastPageRead,
        version = version,
    )

    private companion object {
        const val SOURCE = 1L
        const val URL = "/m"
        const val SERVER_VERSION = 10L
    }
}
