package eu.kanade.tachiyomi.data.track.myanimelist

import eu.kanade.tachiyomi.data.database.models.Track
import tachiyomi.core.common.util.system.RustWave4

internal fun Track.toMyAnimeListStatus(): String? {
    // SY -->
    RustWave4.malToApiStatus(status)?.let { return it.value }
    // SY <--
    return when (status) {
        MyAnimeList.READING -> "reading"
        MyAnimeList.COMPLETED -> "completed"
        MyAnimeList.ON_HOLD -> "on_hold"
        MyAnimeList.DROPPED -> "dropped"
        MyAnimeList.PLAN_TO_READ -> "plan_to_read"
        MyAnimeList.REREADING -> "reading"
        else -> null
    }
}

internal fun getStatus(status: String?): Long {
    // SY -->
    RustWave4.malFromApiStatus(status)?.let { return it }
    // SY <--
    return when (status) {
        "reading" -> MyAnimeList.READING
        "completed" -> MyAnimeList.COMPLETED
        "on_hold" -> MyAnimeList.ON_HOLD
        "dropped" -> MyAnimeList.DROPPED
        "plan_to_read" -> MyAnimeList.PLAN_TO_READ
        else -> MyAnimeList.READING
    }
}
