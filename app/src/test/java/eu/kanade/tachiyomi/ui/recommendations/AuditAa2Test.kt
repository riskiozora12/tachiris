package eu.kanade.tachiyomi.ui.recommendations

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.util.storage.DiskUtil
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga

class AuditAa2Test {

    private class GenreFilter(state: Boolean = false) : Filter.CheckBox("Genre", state)

    @Test
    fun `FilterList equals compares filters and state`() {
        FilterList(GenreFilter(true)) shouldBe FilterList(GenreFilter(true))
        (FilterList(GenreFilter(true)) == FilterList(GenreFilter(false))) shouldBe false
        FilterList(GenreFilter(true)).hashCode() shouldBe FilterList(GenreFilter(true)).hashCode()
    }

    @Test
    fun `buildValidFilename does not end with dot or space after truncation`() {
        val name = DiskUtil.buildValidFilename("a".repeat(239) + ".jpg", 240)
        name.endsWith(".") shouldBe false
        name.endsWith(" ") shouldBe false
        (name.toByteArray(Charsets.UTF_8).size <= 240) shouldBe true
        DiskUtil.buildValidFilename("b".repeat(238) + " .jpg", 240).endsWith(" ") shouldBe false
    }

    private fun item(
        id: Long,
        title: String,
        genres: List<String>,
        read: Long = 0,
        bookmarks: Long = 0,
        total: Long = 10,
        author: String? = null,
    ) = LibraryManga(
        manga = Manga.create().copy(
            id = id,
            ogTitle = title,
            ogGenre = genres,
            ogAuthor = author,
        ),
        categories = emptyList(),
        totalChapters = total,
        readCount = read,
        bookmarkCount = bookmarks,
        latestUpload = null,
        chapterFetchedAt = null,
        lastRead = null,
    )

    @Test
    fun `recommend does not recommend a title from its own signal alone`() {
        val solo = item(1, "Solo", listOf("Action"), read = 5)
        LocalRecommendationsViewModel.recommend(listOf(solo)) shouldBe emptyList()
    }

    @Test
    fun `recommend normalizes genres and dedupes same work`() {
        val training = item(1, "Read", listOf(" Action "), read = 9, total = 10)
        val a = item(2, "Same Work", listOf("action"), author = "Auth")
        val b = item(3, "same work", listOf("ACTION", "action", ""), author = "auth")
        val result = LocalRecommendationsViewModel.recommend(listOf(training, a, b))
        result.size shouldBe 1
        result.single().reasonGenres shouldBe listOf("action")
    }

    @Test
    fun `recommend bookmark spam does not dominate read signal`() {
        val bookmarked = item(1, "Bookmarks", listOf("Drama"), bookmarks = 10_000, total = 10)
        val read = item(2, "Read", listOf("Action"), read = 100, total = 100)
        val drama = item(3, "Drama candidate", listOf("Drama"))
        val action = item(4, "Action candidate", listOf("Action"))
        val result = LocalRecommendationsViewModel.recommend(listOf(bookmarked, read, drama, action))
        result.first().libraryManga.manga.title shouldBe "Action candidate"
    }
}
