package eu.kanade.tachiyomi.network

import android.content.Context
import app.cash.quickjs.QuickJs
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * Util for evaluating JavaScript in sources.
 */
@Suppress("UNUSED", "UNCHECKED_CAST")
@SingleIn(AppScope::class)
class JavaScriptEngine internal constructor(
    private val evaluateOnce: (String) -> Any?,
) {

    @Inject
    constructor(context: Context) : this({ script ->
        // A fresh engine per attempt: a dead sandbox is never reused
        QuickJs.create().use { it.evaluate(script) }
    })

    /**
     * Evaluate arbitrary JavaScript code and get the result as a primtive type
     * (e.g., String, Int).
     *
     * @since extensions-lib 1.4
     * @param script JavaScript to execute.
     * @return Result of JavaScript code as a primitive type.
     */
    suspend fun <T> evaluate(script: String): T = withContext(Dispatchers.Default) {
        // SY -->
        evaluateWithRetry(script) as T
        // SY <--
    }

    // SY -->

    /**
     * Warms the engine up ahead of first use, e.g. after an extension update.
     * Warmup is only an optimisation, so a failure is logged and swallowed:
     * it must never reach the user as a toast or an error.
     */
    suspend fun warmup() {
        try {
            evaluate<Any?>("1")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "JavaScript engine warmup failed" }
        }
    }

    private fun evaluateWithRetry(script: String): Any? {
        try {
            return evaluateOnce(script)
        } catch (e: Exception) {
            if (e is JavaScriptEngineUnavailableException) throw e
            if (!e.isSandboxDead()) throw e
            logcat(LogPriority.WARN, e) { "JavaScript sandbox dead, recreating it and retrying once" }
        }
        try {
            return evaluateOnce(script)
        } catch (e: Exception) {
            // Never wrap our own unavailable error again: a nested evaluate
            // (challenge provider calling back into the engine) would
            // otherwise bury the real sandbox cause under layers of itself.
            if (e is JavaScriptEngineUnavailableException) throw e
            if (!e.isSandboxDead()) throw e
            throw JavaScriptEngineUnavailableException(e)
        }
    }
    // SY <--
}

// SY -->

/**
 * The JavaScript sandbox died again on the retry with a fresh one, so the
 * script could not run at all. The message stays short and honest instead
 * of surfacing the raw sandbox exception to the user.
 */
class JavaScriptEngineUnavailableException(cause: Throwable) : RuntimeException(
    "JavaScript engine unavailable: its sandbox died twice. Try again.",
    cause,
)

// The sandbox type comes from a library bundled with an extension, so it is
// not on this app's classpath and can only be recognised by name.
private fun Throwable.isSandboxDead(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current.javaClass.simpleName == "SandboxDeadException" ||
            current.message?.contains("sandbox dead", ignoreCase = true) == true
        ) {
            return true
        }
        current = current.cause
    }
    return false
}
// SY <--
