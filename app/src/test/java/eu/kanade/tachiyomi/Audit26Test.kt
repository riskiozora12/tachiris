package eu.kanade.tachiyomi

import eu.kanade.domain.chapter.interactor.stableSourceOrders
import eu.kanade.domain.manga.interactor.GetSortTag
import eu.kanade.tachiyomi.ui.reader.loader.isCoverEntry
import exh.util.imageExtension
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** Audit putaran 26 (bagian AO) regression tests. */
class Audit26Test {

    // P26-601: a new chapter on top must not shift every old chapter.
    @Test
    fun `stable source orders keep existing chapters untouched`() {
        stableSourceOrders(listOf(null, 0L, 1L, 2L)) shouldBe listOf(-1L, 0L, 1L, 2L)
        stableSourceOrders(listOf(null, null, -1L, 0L, 1L)) shouldBe listOf(-3L, -2L, -1L, 0L, 1L)
        stableSourceOrders(listOf(5L, 6L)) shouldBe listOf(5L, 6L)
        // Inserted between existing chapters with a gap: interpolate.
        stableSourceOrders(listOf(0L, null, 10L)) shouldBe listOf(0L, 1L, 10L)
        // No gap: renumber once.
        stableSourceOrders(listOf(0L, null, 1L)) shouldBe listOf(0L, 1L, 2L)
        // Brand-new manga.
        stableSourceOrders(listOf(null, null)) shouldBe listOf(0L, 1L)
        // Older chapters appended below keep counting up.
        stableSourceOrders(listOf(0L, 1L, null)) shouldBe listOf(0L, 1L, 2L)
    }

    // P26-405: DataSaver format comes from the path, never query/host.
    @Test
    fun `image extension ignores query and host`() {
        imageExtension("https://x.example/photo?file=.gif") shouldBe ""
        imageExtension("https://x.example/.jpg@token/photo") shouldBe ""
        imageExtension("https://x.example/a/page.JPG?w=100") shouldBe "jpg"
        imageExtension("https://x.example/a/page.png?f=.webp") shouldBe "png"
        imageExtension("https://x.example/a/page") shouldBe ""
    }

    // D-P26-201: duplicate sort-tag names from a foreign restore dedupe.
    @Test
    fun `sort tags dedupe duplicate names`() {
        GetSortTag.mapSortTags(setOf("0|Action", "1|Action", "2|Drama")) shouldBe
            listOf("Action", "Drama")
        GetSortTag.mapSortTags(setOf("junk", "1|Drama", "0|Action")) shouldBe
            listOf("Action", "Drama")
    }

    // P26-807: cover archives are not chapter pages.
    @Test
    fun `cover entries are not pages`() {
        isCoverEntry("cover.cbi") shouldBe true
        isCoverEntry("001.cbi") shouldBe true
        isCoverEntry("cover.jpg") shouldBe true
        isCoverEntry("001.jpg") shouldBe false
        isCoverEntry(null) shouldBe false
    }
}
