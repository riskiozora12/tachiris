package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.sync.service.SyncYomiException
import eu.kanade.tachiyomi.data.sync.service.isTransientNetworkFailure

/**
 * SY-specific file
 */
internal const val AUTOMATIC_SYNC_RETRIES = 3

enum class SyncOutcome {
    COMPLETED,
    RETRYABLE,
    FAILED,
}

internal fun outcomeOf(failure: Throwable): SyncOutcome {
    // A rate limit or a server error that outlived the inline retries is
    // exactly what WorkManager backoff is for; marking it FAILED meant the
    // next attempt waited for the periodic schedule.
    val retryableHttp = failure is SyncYomiException &&
        (failure.code == 429 || (failure.code != null && failure.code in 500..599))
    return if (failure.isTransientNetworkFailure() || retryableHttp) {
        SyncOutcome.RETRYABLE
    } else {
        SyncOutcome.FAILED
    }
}

internal fun outcomeOfFailedSync(failure: Throwable?): SyncOutcome = failure?.let(::outcomeOf) ?: SyncOutcome.FAILED

internal fun shouldRetrySync(outcome: SyncOutcome, automatic: Boolean, runAttemptCount: Int): Boolean =
    outcome == SyncOutcome.RETRYABLE && automatic && runAttemptCount < AUTOMATIC_SYNC_RETRIES
