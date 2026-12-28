package eu.kanade.domain.chapter.interactor

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class SyncChaptersPartialListTest {

    @Test
    fun `automatic update dropping most of a large catalogue is partial`() {
        isPartialChapterList(dbChapterCount = 200, sourceChapterCount = 20, removedChapterCount = 180, manualFetch = false) shouldBe true
    }

    @Test
    fun `manual refresh is the explicit override`() {
        isPartialChapterList(dbChapterCount = 200, sourceChapterCount = 20, removedChapterCount = 180, manualFetch = true) shouldBe false
    }

    @Test
    fun `small catalogues may legitimately lose chapters`() {
        isPartialChapterList(dbChapterCount = 10, sourceChapterCount = 2, removedChapterCount = 8, manualFetch = false) shouldBe false
    }

    @Test
    fun `normal sync with a few removals is not partial`() {
        isPartialChapterList(dbChapterCount = 200, sourceChapterCount = 195, removedChapterCount = 5, manualFetch = false) shouldBe false
    }

    @Test
    fun `mass removal replaced by new chapters is not partial`() {
        // Source re-uploaded everything under new URLs: list size holds up.
        isPartialChapterList(dbChapterCount = 200, sourceChapterCount = 200, removedChapterCount = 200, manualFetch = false) shouldBe false
    }
}
