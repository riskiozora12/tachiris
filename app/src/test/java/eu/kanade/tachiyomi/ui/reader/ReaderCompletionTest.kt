package eu.kanade.tachiyomi.ui.reader

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class ReaderCompletionTest {

    @Test
    fun `last page still loading does not mark the chapter read`() {
        ReaderCompletion.shouldMarkRead(isLastPage = true, pageReady = false) shouldBe false
    }

    @Test
    fun `last page shown marks the chapter read`() {
        ReaderCompletion.shouldMarkRead(isLastPage = true, pageReady = true) shouldBe true
        ReaderCompletion.shouldMarkRead(isLastPage = false, pageReady = true) shouldBe false
    }

    @Test
    fun `extra page shifts the last page by one`() {
        ReaderCompletion.isLastPage(lastIndex = 9, pageIndex = 8, hasExtraPage = true) shouldBe true
        ReaderCompletion.isLastPage(lastIndex = 9, pageIndex = 8, hasExtraPage = false) shouldBe false
        ReaderCompletion.isLastPage(lastIndex = null, pageIndex = 0, hasExtraPage = false) shouldBe false
    }
}
