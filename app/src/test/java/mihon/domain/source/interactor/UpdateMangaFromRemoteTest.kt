package mihon.domain.source.interactor

import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager

/**
 * SY-specific file
 */
class UpdateMangaFromRemoteTest {

    private val manga = Manga.create().copy(id = 1, source = 10, url = "/m", ogTitle = "m")

    private fun interactor(
        chapterRepository: ChapterRepository,
        mangaRepository: MangaRepository,
        syncChapters: SyncChaptersWithSource,
    ) = UpdateMangaFromRemote(
        sourceManager = mockk<SourceManager>(relaxed = true),
        chapterRepository = chapterRepository,
        mangaRepository = mangaRepository,
        syncChaptersWithSource = syncChapters,
        coverCache = mockk<CoverCache>(relaxed = true),
        libraryPreferences = mockk<LibraryPreferences>(relaxed = true),
        downloadManager = mockk<DownloadManager>(relaxed = true),
    )

    private fun source(chaptersProvider: suspend () -> List<SChapter>): Source = object : Source {
        override val id = 10L
        override val name = "fake"
        override val lang = "en"
        override val supportsLatest = false
        override suspend fun getPopularManga(page: Int): MangasPage = throw UnsupportedOperationException()
        override suspend fun getLatestUpdates(page: Int): MangasPage = throw UnsupportedOperationException()
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
            throw UnsupportedOperationException()

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate = SMangaUpdate(
            manga = {
                SManga.create().apply {
                    url = "/m"
                    title = ""
                }
            },
            chapters = chaptersProvider,
        )

        override suspend fun getPageList(chapter: SChapter): List<Page> = throw UnsupportedOperationException()
    }

    @Test
    fun `details only update never evaluates chapters`() = runTest {
        var chaptersEvaluated = false
        val chapterRepository = mockk<ChapterRepository> {
            coEvery { getChapterByMangaId(1) } returns emptyList()
        }
        val mangaRepository = mockk<MangaRepository>(relaxed = true) {
            coEvery { getMangaById(1) } returns manga
            coEvery { updateRemote(any()) } returns true
        }
        val syncChapters = mockk<SyncChaptersWithSource>(relaxed = true)

        val result = interactor(chapterRepository, mangaRepository, syncChapters).invoke(
            source = source {
                chaptersEvaluated = true
                throw IllegalStateException("No chapters")
            },
            manga = manga,
            updateDetails = true,
            updateChapters = false,
        )

        result.isSuccess shouldBe true
        result.getOrThrow().newChapters shouldBe emptyList()
        chaptersEvaluated shouldBe false
        coVerify(exactly = 0) { syncChapters.await(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `chapter update still syncs chapters`() = runTest {
        val chapterRepository = mockk<ChapterRepository> {
            coEvery { getChapterByMangaId(1) } returns emptyList()
        }
        val mangaRepository = mockk<MangaRepository>(relaxed = true) {
            coEvery { getMangaById(1) } returns manga
        }
        val syncChapters = mockk<SyncChaptersWithSource> {
            coEvery { await(any(), any(), any(), any(), any()) } returns emptyList()
        }

        val result = interactor(chapterRepository, mangaRepository, syncChapters).invoke(
            source = source { emptyList() },
            manga = manga,
            updateDetails = false,
            updateChapters = true,
        )

        result.isSuccess shouldBe true
        coVerify(exactly = 1) { syncChapters.await(any(), any(), any(), any(), any()) }
    }
}
