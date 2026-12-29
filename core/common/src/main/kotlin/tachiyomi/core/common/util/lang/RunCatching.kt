package tachiyomi.core.common.util.lang

import kotlinx.coroutines.CancellationException

/**
 * Like [runCatching], but cancellation is rethrown instead of captured, so a
 * cancelled caller never reports its own cancellation as a failure.
 */
suspend inline fun <T> runCatchingCancellable(crossinline block: suspend () -> T): Result<T> {
    return try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
