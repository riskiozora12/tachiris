package eu.kanade.tachiyomi.data.track

import android.content.Context
import androidx.annotation.CallSuper
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.model.TrackMangaMetadata
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okhttp3.OkHttpClient
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.track.interactor.TrackWorkGuard
import tachiyomi.domain.track.interactor.UpsertTrack
import tachiyomi.i18n.MR
import tachiyomi.domain.track.model.Track as DomainTrack

abstract class BaseTracker(
    override val id: Long,
    override val name: String,
    dependencies: TrackerDependencies,
) : Tracker {

    val trackPreferences: TrackPreferences = dependencies.trackPreferences
    val networkService: NetworkHelper by dependencies.networkHelper

    private val context: Context = dependencies.context
    private val addTracks: AddTracks by dependencies.addTracks
    private val upsertTrack: UpsertTrack by dependencies.upsertTrack

    override val client: OkHttpClient
        get() = networkService.client

    // Application and remote support for reading dates
    override val supportsReadingDates: Boolean = false

    override val supportsPrivateTracking: Boolean = false

    // TODO: Store all scores as 10 point in the future maybe?
    override fun get10PointScore(track: DomainTrack): Double {
        return track.score
    }

    override fun indexToScore(index: Int): Double {
        return index.toDouble()
    }

    @CallSuper
    override fun logout() {
        trackPreferences.setCredentials(this, "", "")
        // Cancelling an account switch (or a failed login that had
        // already saved credentials) ends the quarantine; the owner
        // identity stays, so logging the other account in again
        // re-detects the switch.
        trackPreferences.trackAccountSwitchPending(this).set(false)
    }

    /** P22-TRK-01: true while an account switch awaits the user's choice. */
    val accountSwitchPending: Boolean
        get() = trackPreferences.trackAccountSwitchPending(this).get()

    override val isLoggedIn: Boolean
        get() = getUsername().isNotEmpty() &&
            getPassword().isNotEmpty() &&
            !accountSwitchPending

    override val isLoggedInFlow: Flow<Boolean> by lazy {
        combine(
            trackPreferences.trackUsername(this).changes(),
            trackPreferences.trackPassword(this).changes(),
            trackPreferences.trackAccountSwitchPending(this).changes(),
        ) { username, password, pending ->
            username.isNotEmpty() && password.isNotEmpty() && !pending
        }
    }

    final override val isRefreshingFlow: StateFlow<Boolean>
        field: MutableStateFlow<Boolean> = MutableStateFlow(false)

    final override val refreshResultFlow: SharedFlow<RefreshResult>
        field: MutableSharedFlow<RefreshResult> = MutableSharedFlow(extraBufferCapacity = 1)

    final override suspend fun refreshUser() {
        isRefreshingFlow.value = true
        try {
            updateUserConfig()
            refreshResultFlow.emit(RefreshResult.Success)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e) { "Failed to update user config id=$id" }
            refreshResultFlow.emit(
                RefreshResult.Error(
                    e.message?.takeIf { it.isNotBlank() }
                        ?: context.stringResource(MR.strings.unknown_error),
                ),
            )
        } finally {
            isRefreshingFlow.value = false
        }
    }

    // does the actual remote calls shielded from outside access to guarantee proper refresh flow setting
    protected abstract suspend fun updateUserConfig()

    override fun getUsername() = trackPreferences.trackUsername(this).get()

    override fun getDisplayUsername(): String = trackPreferences.trackDisplayUsername(this).get()

    override fun saveDisplayUsername(displayName: String) = trackPreferences.trackDisplayUsername(this).set(displayName)

    override fun getPassword() = trackPreferences.trackPassword(this).get()

    override fun saveCredentials(username: String, password: String) {
        // P22-TRK-01: detect an account switch. Generic placeholder
        // usernames (enhanced/self-hosted trackers) carry no identity.
        if (username.isNotEmpty() && username != "user") {
            val owner = trackPreferences.trackOwnerUsername(this).get()
            when {
                owner.isEmpty() -> trackPreferences.trackOwnerUsername(this).set(username)
                owner != username -> {
                    trackPreferences.trackAccountSwitchPending(this).set(true)
                    context.toast(
                        "Akun $name berbeda dari akun pemilik track lokal. " +
                            "Sinkronisasi ditahan; buka Pengaturan > Tracking untuk memilih.",
                    )
                }
            }
        }
        trackPreferences.setCredentials(this, username, password)
    }

    /** Resolve a pending account switch after the user chose in settings. */
    fun resolveAccountSwitch() {
        val username = getUsername()
        if (username.isNotEmpty() && username != "user") {
            trackPreferences.trackOwnerUsername(this).set(username)
        }
        trackPreferences.trackAccountSwitchPending(this).set(false)
    }

    override suspend fun register(item: Track, mangaId: Long): Boolean {
        item.manga_id = mangaId
        return try {
            addTracks.bind(this, item, mangaId)
            true
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e) { "Failed to register track id=$id" }
            withContext(Dispatchers.Main) {
                // IDN-02: localized tracker error, never raw/empty/null.
                context.toast(
                    context.stringResource(
                        MR.strings.track_error,
                        name,
                        e.message?.takeIf { it.isNotBlank() }
                            ?: context.stringResource(MR.strings.unknown_error),
                    ),
                )
            }
            false
        }
    }

    /**
     * P19-101: a completed series that gains new chapters must drop back to
     * reading when the user reads one of them below the new total, instead of
     * pushing COMPLETED with a stale finish date.
     */
    protected fun reopenCompletedIfNewChapters(track: Track, didReadChapter: Boolean) {
        reopenCompletedIfNewChapters(track, didReadChapter, getCompletionStatus(), getReadingStatus())
    }

    /**
     * P19-110: stamp the start date on the first progress (prologue 0.5
     * included), but never overwrite a start date that already exists.
     */
    protected fun stampStartDateIfUnset(track: Track) {
        stampStartDateIfUnset(track, System.currentTimeMillis())
    }

    override suspend fun setRemoteStatus(track: Track, status: Long) {
        track.status = status
        if (track.status == getCompletionStatus() && track.total_chapters != 0L) {
            track.last_chapter_read = track.total_chapters.toDouble()
        }
        updateRemote(track)
    }

    override suspend fun setRemoteLastChapterRead(track: Track, chapterNumber: Int) {
        if (
            track.last_chapter_read == 0.0 &&
            track.last_chapter_read < chapterNumber &&
            track.status != getRereadingStatus()
        ) {
            track.status = getReadingStatus()
        }
        track.last_chapter_read = chapterNumber.toDouble()
        if (track.total_chapters != 0L && track.last_chapter_read.toLong() == track.total_chapters) {
            track.status = getCompletionStatus()
            track.finished_reading_date = System.currentTimeMillis()
        }
        updateRemote(track)
    }

    override suspend fun setRemoteScore(track: Track, scoreString: String) {
        // SY -->
        // A score the picker cannot represent (e.g. MangaBaka 85 on a step-10
        // list) keeps its current value instead of indexToScore(-1).
        val index = getScoreList().indexOf(scoreString)
        if (index >= 0) {
            track.score = indexToScore(index)
        }
        // SY <--
        updateRemote(track)
    }

    override suspend fun setRemoteStartDate(track: Track, epochMillis: Long) {
        track.started_reading_date = epochMillis
        updateRemote(track)
    }

    override suspend fun setRemoteFinishDate(track: Track, epochMillis: Long) {
        track.finished_reading_date = epochMillis
        updateRemote(track)
    }

    override suspend fun setRemotePrivate(track: Track, private: Boolean) {
        track.private = private
        updateRemote(track)
    }

    // SY -->
    override suspend fun getMangaMetadata(track: DomainTrack): TrackMangaMetadata? {
        throw NotImplementedError("Not implemented.")
    }

    override suspend fun searchById(id: String): TrackSearch? {
        throw NotImplementedError("Not implemented.")
    }
    // SY <--

    private suspend fun updateRemote(track: Track): Unit = withContext(Dispatchers.IO) {
        try {
            update(track)
            track.toDomainTrack(idRequired = false)?.let {
                upsertTrack.await(it)
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to update remote track data id=$id" }
            withContext(Dispatchers.Main) {
                // IDN-02: localized tracker error, never raw/empty/null.
                context.toast(
                    context.stringResource(
                        MR.strings.track_error,
                        name,
                        e.message?.takeIf { it.isNotBlank() }
                            ?: context.stringResource(MR.strings.unknown_error),
                    ),
                )
            }
        }
    }
}

sealed interface RefreshResult {
    data object Success : RefreshResult
    data class Error(val msg: String) : RefreshResult
}

/** Pure seam for P19-101, unit-testable without Android. */
internal fun reopenCompletedIfNewChapters(
    track: Track,
    didReadChapter: Boolean,
    completionStatus: Long,
    readingStatus: Long,
) {
    if (didReadChapter &&
        track.status == completionStatus &&
        track.total_chapters > 0 &&
        track.last_chapter_read < track.total_chapters.toDouble()
    ) {
        track.status = readingStatus
        track.finished_reading_date = 0L
    }
}

/** Pure seam for P19-110, unit-testable without Android. */
internal fun stampStartDateIfUnset(track: Track, nowMillis: Long) {
    if (track.started_reading_date == 0L && track.last_chapter_read > 0.0) {
        track.started_reading_date = nowMillis
    }
}
