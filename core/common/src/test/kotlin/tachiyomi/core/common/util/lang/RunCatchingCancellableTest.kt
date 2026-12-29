package tachiyomi.core.common.util.lang

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.io.IOException

class RunCatchingCancellableTest {

    @Test
    fun `success returns value`() = runTest {
        runCatchingCancellable { 42 }.getOrThrow() shouldBe 42
    }

    @Test
    fun `network failure is captured instead of crashing the caller`() = runTest {
        val result = runCatchingCancellable<String> { throw IOException("offline") }
        result.isFailure shouldBe true
        result.exceptionOrNull()?.message shouldBe "offline"
    }

    @Test
    fun `cancellation is rethrown, never captured`() = runTest {
        shouldThrow<CancellationException> {
            runCatchingCancellable<String> { throw CancellationException("cancelled") }
        }
    }
}
