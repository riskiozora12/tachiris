package eu.kanade.domain.track.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.TrackWorkGuard
import tachiyomi.domain.track.interactor.UpsertTrack

@Inject
class RefreshTracks(
    private val getTracks: GetTracks,
    private val trackerManager: TrackerManager,
    private val upsertTrack: UpsertTrack,
    private val syncChapterProgressWithTrack: SyncChapterProgressWithTrack,
) {

    /**
     * Fetches updated tracking data from all logged in trackers.
     *
     * @return Failed updates.
     */
    suspend fun await(mangaId: Long): List<Pair<Tracker?, Throwable>> {
        return supervisorScope {
            return@supervisorScope getTracks.await(mangaId)
                .map { it to trackerManager.get(it.trackerId) }
                .filter { (_, service) -> service?.isLoggedIn == true }
                .map { (track, service) ->
                    val generation = TrackWorkGuard.generation(mangaId, track.trackerId)
                    async(Dispatchers.IO) {
                        return@async try {
                            // P22-TRK-02: serialize with unregister.
                            TrackWorkGuard.withLock(mangaId, track.trackerId) {
                                if (TrackWorkGuard.isCurrent(mangaId, track.trackerId, generation)) {
                                    val updatedTrack = service!!.refresh(track.toDbTrack()).toDomainTrack()!!
                                    if (TrackWorkGuard.isCurrent(mangaId, track.trackerId, generation)) {
                                        upsertTrack.await(updatedTrack)
                                        syncChapterProgressWithTrack.await(mangaId, updatedTrack, service)
                                    }
                                }
                            }
                            null
                        } catch (e: Exception) {
                            // P22-TRK-10: cancellation is not a refresh error.
                            if (e is CancellationException) throw e
                            service to e
                        }
                    }
                }
                .awaitAll()
                .filterNotNull()
        }
    }
}
