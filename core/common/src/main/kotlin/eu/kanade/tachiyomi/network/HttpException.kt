package eu.kanade.tachiyomi.network

import okhttp3.Response
import tachiyomi.core.common.util.system.RustWave3

/**
 * Exception that handles HTTP codes considered not successful by OkHttp.
 * Use it to have a standardized error message in the app across the extensions.
 *
 * @see Response.isSuccessful
 * @since tachiyomix 1.6
 * @param code [Int] the HTTP status code
 * @param retryAfterSeconds server-provided Retry-After delay, when present
 */
class HttpException(
    val code: Int,
    /* SY --> */
    val retryAfterSeconds: Long? = null /* SY <-- */,
) : IllegalStateException("HTTP error $code")

// SY -->

/**
 * Parses a delta-seconds Retry-After value. Junk and negatives are ignored;
 * huge values are capped instead of overflowing into a tiny delay.
 */
fun parseRetryAfterSeconds(value: String?): Long? {
    RustWave3.parseRetryAfterSeconds(value)?.let { return it.value }
    val seconds = value?.trim()?.toLongOrNull() ?: return null
    if (seconds < 0) return null
    return minOf(seconds, MAX_RETRY_AFTER_SECONDS)
}

private const val MAX_RETRY_AFTER_SECONDS = 86_400L
// SY <--
