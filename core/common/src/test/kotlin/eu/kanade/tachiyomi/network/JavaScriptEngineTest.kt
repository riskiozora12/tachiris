package eu.kanade.tachiyomi.network

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class JavaScriptEngineTest {

    // The sandbox type comes from an extension's own bundled library, so the
    // app only ever sees it by name; this stands in for that exception.
    private class SandboxDeadException : RuntimeException("sandbox dead")

    @Test
    fun `dead sandbox is recreated and the script succeeds on the retry`() = runTest {
        val attempts = AtomicInteger(0)
        val engine = JavaScriptEngine {
            if (attempts.incrementAndGet() == 1) throw SandboxDeadException()
            "solved"
        }

        engine.evaluate<String>("challenge") shouldBe "solved"
        attempts.get() shouldBe 2
    }

    @Test
    fun `sandbox dead twice fails once with a concise honest error`() = runTest {
        val attempts = AtomicInteger(0)
        val engine = JavaScriptEngine {
            attempts.incrementAndGet()
            throw SandboxDeadException()
        }

        val error = try {
            engine.evaluate<String>("challenge")
            null
        } catch (e: Exception) {
            e
        }

        error.shouldBeInstanceOf<JavaScriptEngineUnavailableException>()
        attempts.get() shouldBe 2
        (error.message ?: "") shouldNotContain "SandboxDeadException"
        (error.message ?: "") shouldNotContain "Execution failed"
        // The real sandbox cause stays in the chain, unwrapped by layers
        // of our own unavailable error.
        // Coroutine stacktrace recovery may copy the exception across
        // withContext, adding a layer of itself; the sandbox cause must
        // still be the root.
        val chain = generateSequence(error as Throwable?) { it.cause }
            .map { it.javaClass.simpleName }
            .toList()
        chain.first() shouldBe "JavaScriptEngineUnavailableException"
        chain.last() shouldBe "SandboxDeadException"
    }

    @Test
    fun `a script error is not retried`() = runTest {
        val attempts = AtomicInteger(0)
        val engine = JavaScriptEngine {
            attempts.incrementAndGet()
            throw IllegalStateException("ReferenceError: x is not defined")
        }

        val error = try {
            engine.evaluate<String>("x")
            null
        } catch (e: Exception) {
            e
        }

        error.shouldBeInstanceOf<IllegalStateException>()
        attempts.get() shouldBe 1
    }

    @Test
    fun `warmup failure is silent`() = runTest {
        val engine = JavaScriptEngine { throw SandboxDeadException() }

        // Must return normally: a failed warmup is log-only, never a toast
        engine.warmup()
    }
}
