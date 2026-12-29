package eu.kanade.tachiyomi.ui.browse.source

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.source.model.Source

/**
 * SY-specific file
 */
class SourceSearchTest {

    private val source = Source(
        id = 1L,
        lang = "id",
        name = "KomikIndo",
        supportsLatest = true,
        isStub = false,
    )

    @Test
    fun `blank or null query matches everything`() {
        sourceMatchesQuery(source, null) shouldBe true
        sourceMatchesQuery(source, "") shouldBe true
        sourceMatchesQuery(source, "   ") shouldBe true
    }

    @Test
    fun `name match is case-insensitive and partial`() {
        sourceMatchesQuery(source, "komik") shouldBe true
        sourceMatchesQuery(source, "INDO") shouldBe true
        sourceMatchesQuery(source, "mikind") shouldBe true
    }

    @Test
    fun `language code matches`() {
        sourceMatchesQuery(source, "id") shouldBe true
    }

    @Test
    fun `comma subqueries match any, like the Extensions tab`() {
        sourceMatchesQuery(source, "manga, komik") shouldBe true
        sourceMatchesQuery(source, "manga, scan") shouldBe false
    }

    @Test
    fun `non-matching query fails`() {
        sourceMatchesQuery(source, "mangadex") shouldBe false
    }
}
