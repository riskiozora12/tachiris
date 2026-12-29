package eu.kanade.tachiyomi.data.sync

/**
 * SY-specific file
 *
 * Wall clocks on two devices can disagree, and a clock can jump. Sync must not turn that into
 * permanent data loss: deletion inference ("present on one side only and older than the last
 * sync, so it was deleted on the other") is only safe when the timestamps it compares are
 * believable. When they are not, keep everything (union) and let a later, sane sync settle it.
 */

/** How far a timestamp may be in the future before it is treated as a wrong clock, not an edit. */
internal const val SYNC_CLOCK_SKEW_TOLERANCE_SECONDS = 300L

/**
 * The last-sync instant deletion inference may use, or 0 to disable inference entirely.
 * A last sync in the future means this clock was ahead (or jumped back); a remote edit in the
 * future means the other clock is ahead (or this one is behind). Either way, an item that only
 * exists on one side may be a new addition with a small timestamp, not a deletion.
 */
internal fun deletionGateSeconds(
    lastSyncSeconds: Long,
    nowSeconds: Long,
    remoteNewestModifiedSeconds: Long,
): Long {
    if (lastSyncSeconds <= 0) return 0
    if (lastSyncSeconds > nowSeconds + SYNC_CLOCK_SKEW_TOLERANCE_SECONDS) return 0
    if (remoteNewestModifiedSeconds > nowSeconds + SYNC_CLOCK_SKEW_TOLERANCE_SECONDS) return 0
    return lastSyncSeconds
}

/**
 * A delta starting in the future would skip every edit made until the clock catches up, so the
 * next sync has to carry the whole library instead.
 */
internal fun deltaStartIsInFuture(lastPushedAtSeconds: Long, nowSeconds: Long): Boolean =
    lastPushedAtSeconds > nowSeconds + SYNC_CLOCK_SKEW_TOLERANCE_SECONDS

/**
 * A tombstone stamped by a clock that was ahead must not keep deleting local edits made after
 * the deletion in real time. Clamp its effective time to shortly after now.
 */
internal fun clampTombstoneActionTime(actionTimeSeconds: Long, nowSeconds: Long): Long =
    minOf(actionTimeSeconds, nowSeconds + SYNC_CLOCK_SKEW_TOLERANCE_SECONDS)
