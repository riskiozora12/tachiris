package tachiyomi.domain.track.interactor

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * P22-TRK-02: serializes tracker work per (manga, tracker) and generations
 * it. Unregister bumps the generation and deletes under the same lock that
 * refresh/update work holds, so work that started before unregister either
 * finishes first (then unregister deletes local + remote after it) or sees
 * a stale generation afterwards and drops its upsert instead of
 * resurrecting the row / recreating the remote entry.
 */
object TrackWorkGuard {
    private val locks = ConcurrentHashMap<Pair<Long, Long>, Mutex>()
    private val generations = ConcurrentHashMap<Pair<Long, Long>, AtomicLong>()

    fun generation(mangaId: Long, trackerId: Long): Long =
        generations.getOrPut(mangaId to trackerId) { AtomicLong(0) }.get()

    fun bump(mangaId: Long, trackerId: Long) {
        generations.getOrPut(mangaId to trackerId) { AtomicLong(0) }.incrementAndGet()
    }

    fun isCurrent(mangaId: Long, trackerId: Long, generation: Long): Boolean =
        generation(mangaId, trackerId) == generation

    suspend fun <T> withLock(mangaId: Long, trackerId: Long, block: suspend () -> T): T =
        locks.getOrPut(mangaId to trackerId) { Mutex() }.withLock { block() }
}
