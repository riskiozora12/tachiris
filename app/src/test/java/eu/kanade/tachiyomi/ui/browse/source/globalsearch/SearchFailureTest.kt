package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Test

class SearchFailureTest {

    @Test
    fun `extension Errors fail the source row instead of crashing global search`() {
        isSourceSearchFailure(NoClassDefFoundError("x")) shouldBe true
        isSourceSearchFailure(ExceptionInInitializerError()) shouldBe true
        isSourceSearchFailure(AbstractMethodError()) shouldBe true
        isSourceSearchFailure(IllegalStateException()) shouldBe true
    }

    @Test
    fun `cancellation and fatal VM errors still propagate`() {
        isSourceSearchFailure(CancellationException()) shouldBe false
        isSourceSearchFailure(OutOfMemoryError()) shouldBe false
        isSourceSearchFailure(StackOverflowError()) shouldBe false
    }
}
