package tachiyomi.domain.track.interactor

import dev.zacsweers.metro.Inject
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.repository.TrackRepository

@Inject
class UpsertTrack(
    private val trackRepository: TrackRepository,
) {

    suspend fun await(track: Track) {
        try {
            trackRepository.upsert(track)
        } catch (e: Exception) {
            // P19-105: never swallow DB errors; callers must not treat a
            // failed write as success (e.g. dropping the delayed queue).
            logcat(LogPriority.ERROR, e)
            throw e
        }
    }

    suspend fun awaitAll(tracks: List<Track>) {
        try {
            trackRepository.upsertAll(tracks)
        } catch (e: Exception) {
            // P19-105: never swallow DB errors; callers must not treat a
            // failed write as success (e.g. dropping the delayed queue).
            logcat(LogPriority.ERROR, e)
            throw e
        }
    }
}
