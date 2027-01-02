package eu.kanade.tachiyomi.data.track.bangumi

import eu.kanade.tachiyomi.data.database.models.Track
import tachiyomi.core.common.util.system.RustWave4

internal fun Track.toApiStatus(): Int {
    // SY -->
    RustWave4.bangumiToApiStatus(status)?.let { return it }
    // SY <--
    return when (status) {
        Bangumi.PLAN_TO_READ -> 1
        Bangumi.COMPLETED -> 2
        Bangumi.READING -> 3
        Bangumi.ON_HOLD -> 4
        Bangumi.DROPPED -> 5
        else -> throw NotImplementedError("Unknown status: $status")
    }
}
