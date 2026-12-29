package eu.kanade.domain.track.interactor

import android.content.Context
import dev.zacsweers.metro.Inject
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.domain.track.service.DelayedTrackingUpdateWorker
import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.mdlist.MdList
import exh.md.utils.FollowStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import logcat.LogPriority
import mihon.core.common.extensions.toInstantOrNull
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.TrackWorkGuard
import tachiyomi.domain.track.interactor.UpsertTrack
import eu.kanade.tachiyomi.data.database.models.Track as DbTrack
import tachiyomi.domain.track.model.Track as DomainTrack

@Inject
class TrackChapter(
    private val getTracks: GetTracks,
    private val trackerManager: TrackerManager,
    private val upsertTrack: UpsertTrack,
    private val delayedTrackingStore: DelayedTrackingStore,
) {

    suspend fun await(context: Context, mangaId: Long, chapterNumber: Double, setupJobOnFailure: Boolean = true) {
        coroutineScope {
            val tracks = getTracks.await(mangaId)
            if (tracks.isEmpty()) return@coroutineScope

            tracks.mapNotNull { track ->
                val service = trackerManager.get(track.trackerId)
                if (
                    service == null ||
                    !service.isLoggedIn ||
                    chapterNumber <= track.lastChapterRead /* SY --> */ ||
                    (service is MdList && track.status == FollowStatus.UNFOLLOWED.long)/* SY <-- */
                ) {
                    return@mapNotNull null
                }

                val generation = TrackWorkGuard.generation(mangaId, track.trackerId)
                async {
                    runCatching {
                        try {
                            val refreshedTrack = service.refresh(track.toDbTrack())
                                .toDomainTrack(idRequired = true)!!
                            // SY -->
                            // 5-01: the local copy can be stale. If the remote
                            // is already ahead, reading an older chapter must
                            // not push progress (or on-hold/dropped status)
                            // backwards; just sync the fresher remote locally.
                            if (!shouldPushChapterProgress(refreshedTrack.lastChapterRead, chapterNumber)) {
                                upsertTrack.await(refreshedTrack)
                                delayedTrackingStore.remove(track.id)
                                return@runCatching
                            }
                            // SY <--
                            val updatedTrack = refreshedTrack.copy(lastChapterRead = chapterNumber)
                            // P16-201: persist what update() produced (COMPLETED
                            // status, finish date, healed library_id, server
                            // normalization), not the pre-update snapshot.
                            val result = service.update(updatedTrack.toDbTrack(), true)
                            upsertTrack.await(mergeTrackUpdateResult(updatedTrack, result))
                            delayedTrackingStore.remove(track.id)
                        } catch (e: Exception) {
                            delayedTrackingStore.add(track.id, chapterNumber)
                            if (setupJobOnFailure) {
                                DelayedTrackingUpdateWorker.setupTask(context)
                            }
                            throw e
                        }
                    }
                }
            }
                .awaitAll()
                .mapNotNull { it.exceptionOrNull() }
                .forEach { logcat(LogPriority.WARN, it) }
        }
    }
}

// SY -->

/** 5-01: only a chapter beyond the refreshed remote progress may be pushed. */
internal fun shouldPushChapterProgress(remoteLastChapterRead: Double, chapterNumber: Double): Boolean {
    return chapterNumber > remoteLastChapterRead
}
// SY <--

/**
 * Merges a tracker `update()` result into the track that gets persisted.
 *
 * Most trackers mutate and return the [DbTrack] they were given, but some
 * return a freshly parsed one (e.g. Hikka) whose local identity fields
 * (id, mangaId, title, remoteUrl) are blank. Identity always comes from
 * [before]; personal/remote state comes from [result], falling back to
 * [before] where the result carries no value, so a blank result can never
 * wipe local data.
 */
internal fun mergeTrackUpdateResult(before: DomainTrack, result: DbTrack): DomainTrack {
    val merged = result.toDomainTrack(idRequired = false) ?: return before
    return before.copy(
        remoteId = merged.remoteId.takeIf { it != 0L } ?: before.remoteId,
        libraryId = merged.libraryId?.takeIf { it != 0L } ?: before.libraryId,
        title = merged.title.ifBlank { before.title },
        lastChapterRead = maxOf(before.lastChapterRead, merged.lastChapterRead),
        totalChapters = merged.totalChapters.takeIf { it != 0L } ?: before.totalChapters,
        status = merged.status,
        score = merged.score.takeIf { it != 0.0 } ?: before.score,
        remoteUrl = merged.remoteUrl.ifBlank { before.remoteUrl },
        startDate = merged.startDate ?: before.startDate,
        finishDate = merged.finishDate ?: before.finishDate,
        private = before.private || merged.private,
    )
}
