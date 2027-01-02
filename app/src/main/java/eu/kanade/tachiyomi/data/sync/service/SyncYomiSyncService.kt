package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import android.os.Build
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.data.sync.fingerprintsFor
import eu.kanade.tachiyomi.data.sync.fullSyncDue
import eu.kanade.tachiyomi.data.sync.recordUnappliedMergeAnswer
import eu.kanade.tachiyomi.data.sync.settingsCoverage
import eu.kanade.tachiyomi.data.sync.withoutDeletedSourceCategories
import eu.kanade.tachiyomi.util.system.isPreviewBuildType
import exh.syDebugVersion
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat
import org.apache.http.HttpStatus
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.RustWave4
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.i18n.MR

/**
 * SY-specific file
 */
class SyncYomiSyncService(
    context: Context,
    json: Json,
    syncPreferences: SyncPreferences,
    private val notifier: SyncNotifier,

    private val protoBuf: ProtoBuf,
    private val mangaRepository: MangaRepository,
    private val historyRepository: HistoryRepository,
    private val chapterRepository: ChapterRepository? = null,
) : SyncService(context, json, syncPreferences) {

    private val server = syncPreferences.syncServer()

    private val api by lazy {
        SyncYomiApi(
            http = RetryingHttp(SyncHttpClient.shared),
            host = syncPreferences.clientHost.get(),
            apiKey = syncPreferences.clientAPIKey.get(),
            deviceId = syncPreferences.uniqueDeviceID(),
            deviceName = Build.MODEL,
            appVersion = syncAppVersion(BuildConfig.VERSION_NAME, syDebugVersion.takeIf { isPreviewBuildType }),
            protoBuf = protoBuf,
            json = json,
            extraHeadersEnabled = syncPreferences.clientExtraHeadersEnabled.get(),
            extraHeaders = syncPreferences.clientExtraHeaders.get(),
        )
    }

    private val deletionUpload by lazy {
        DeletionUpload(api, syncPreferences, mangaRepository, historyRepository, server, chapterRepository = chapterRepository)
    }

    private val categoryDeletions = MergeCategoryDeletions(syncPreferences, server)

    @Serializable
    private data class SyncEvent(
        val event: SyncEventStatus,
        @SerialName("device_id")
        val deviceId: String? = null,
        @SerialName("device_name")
        val deviceName: String? = null,
        val message: String? = null,
    )

    @Serializable
    private enum class SyncEventStatus {
        SYNC_STARTED,
        SYNC_SUCCESS,
        SYNC_FAILED,
        SYNC_ERROR,
        SYNC_CANCELLED,
    }

    override suspend fun doSync(syncData: SyncData, full: Boolean, itemsMode: Boolean, knownFields: String?): SyncResult {
        reportSyncEvent(SyncEventStatus.SYNC_STARTED)

        var v2 = false
        try {
            v2 = supportsV2()
            return if (v2) {
                doSyncV2(syncData, full, itemsMode, knownFields)
            } else {
                doSyncV1(syncData)
            }
        } catch (e: Exception) {
            if (e is CancellationException) {
                reportSyncEvent(SyncEventStatus.SYNC_CANCELLED, e.message)
                throw e
            }
            logcat(LogPriority.ERROR) { "Error syncing: ${e.message}" }
            notifier.showSyncError(e.message)
            reportSyncEvent(SyncEventStatus.SYNC_ERROR, e.message)
            return SyncResult(null, changed = false, protocolV2 = v2, failure = e)
        } catch (e: OutOfMemoryError) {
            logcat(LogPriority.ERROR) { "Out of memory while syncing" }
            notifier.showSyncError("Not enough memory to sync this library")
            reportSyncEvent(SyncEventStatus.SYNC_ERROR, "OutOfMemoryError")
            return SyncResult(null, changed = false, protocolV2 = v2, failure = e)
        }
    }

    /**
     * Protocol v1: download, merge locally, upload the merged library.
     */
    private suspend fun doSyncV1(syncData: SyncData): SyncResult {
        val (remoteData, etag) = pullSyncData()

        val finalSyncData = if (remoteData != null) {
            assert(etag.isNotEmpty()) { "ETag should never be empty if remote data is not null" }
            logcat(LogPriority.DEBUG, "SyncService") {
                "Try update remote data with ETag($etag)"
            }
            mergeSyncData(syncData, remoteData)
        } else {
            // init or overwrite remote data
            logcat(LogPriority.DEBUG) {
                "Try overwrite remote data with ETag($etag)"
            }
            syncData
        }

        val pushCode = pushSyncData(finalSyncData, etag)

        if (pushCode in 200..299) {
            reportSyncEvent(SyncEventStatus.SYNC_SUCCESS)
            return SyncResult(finalSyncData.backup, changed = remoteData != null, protocolV2 = false)
        }

        // A failed push (412: another device synced first, or any HTTP error) must not settle:
        // applying the merge locally and advancing the sync state would make the next sync
        // read the other device's additions as deleted here and erase them permanently.
        reportSyncEvent(SyncEventStatus.SYNC_FAILED, "Failed to push sync data")
        return SyncResult(
            backup = null,
            changed = false,
            protocolV2 = false,
            failure = SyncYomiException("Failed to push sync data", pushCode),
        )
    }

    /**
     * Protocol v2: the server merges. We upload what changed since the last successful sync (or the whole
     * library when [full]) and restore whatever the server says we are missing. No local merge.
     */
    private suspend fun doSyncV2(syncData: SyncData, full: Boolean, itemsMode: Boolean, knownFields: String?): SyncResult {
        val backup = syncData.backup ?: return SyncResult(null, changed = false, protocolV2 = true)

        val submittedSourceCategories = if (itemsMode) {
            syncPreferences.pendingSourceCategoryDeletions().mapTo(mutableSetOf()) { it.uid }
        } else {
            emptySet()
        }
        deletionUpload.submit(sourceCategoriesAsItems = itemsMode)

        val pendingCategories = categoryDeletions.pending(sourceCategoriesAsItems = itemsMode)
        val answer = try {
            api.merge(
                MergeRequest(
                    backup = backup.copy(items = withoutDeletedSourceCategories(backup.items, submittedSourceCategories)),
                    cursor = syncPreferences.syncCursor.get(),
                    full = full,
                    deletedCategories = pendingCategories.categoryUids,
                    deletedSourceCategories = pendingCategories.sourceCategoryUids,
                    knownFields = knownFields,
                ),
            )
        } catch (e: SyncYomiException) {
            if (e.code != null) reportSyncEvent(SyncEventStatus.SYNC_FAILED, "Server answered ${e.code}")
            throw e
        }
        val remote = answer.backup
        val cursor = answer.cursor
        val changed = answer.changed
        // A cursor that went backwards (server restored from an old backup)
        // cannot be trusted for deltas; heal with a full sync next time.
        val cursorWentBackwards = !full && cursor < syncPreferences.syncCursor.get()
        val fullRequested = answer.fullRequested || cursorWentBackwards

        syncPreferences.recordUnappliedMergeAnswer(cursor)
        // Only drop the uids we actually sent; a category deleted during the request stays pending.
        categoryDeletions.forget(pendingCategories)
        logcat(LogPriority.DEBUG) { "SyncYomi v2 merge done: cursor=$cursor changed=$changed fullRequested=$fullRequested" }
        return SyncResult(remote, changed = changed, protocolV2 = true, fullRequested = fullRequested, wasFull = full)
    }

    override suspend fun onAnswerApplied(result: SyncResult, success: Boolean) {
        if (success) {
            if (result.wasFull) syncPreferences.lastFullSync.set(Clock.System.now().toEpochMilliseconds())
            reportSyncEvent(SyncEventStatus.SYNC_SUCCESS)
        } else {
            reportSyncEvent(SyncEventStatus.SYNC_FAILED, "Answer was not applied locally")
        }
    }

    override suspend fun needsFullSync(): Boolean {
        if (!supportsV2()) return true
        return fullSyncDue(
            cursor = syncPreferences.syncCursor.get(),
            fullRequested = syncPreferences.fullSyncRequested.get(),
            lastFullSyncMillis = syncPreferences.lastFullSync.get(),
            settingsRecorded = syncPreferences.syncedSettings().fingerprintsFor(syncPreferences.getSyncSettings().settingsCoverage()) != null,
            now = Clock.System.now(),
        )
    }

    private val capabilityProbe by lazy { CapabilityProbe(syncPreferences, api::capabilities) }

    /**
     * Whether the server speaks protocol v2 (`GET /api/sync/v2/capabilities`: 200 means v2, 404 an old server;
     * anything else is a transient failure and is not cached).
     */
    suspend fun supportsV2(): Boolean = capabilityProbe.supportsV2()

    private suspend fun pullSyncData(): Pair<SyncData?, String> {
        val lastETag = syncPreferences.lastSyncEtag.get()
        val response = api.pullContent(ifNoneMatch = lastETag)

        if (response.code == HttpStatus.SC_NOT_MODIFIED) {
            // not modified
            assert(lastETag.isNotEmpty())
            logcat(LogPriority.INFO) {
                "Remote server not modified"
            }
            return Pair(null, lastETag)
        } else if (response.code == HttpStatus.SC_NOT_FOUND) {
            // maybe got deleted from remote
            return Pair(null, "")
        }

        if (response.isSuccessful) {
            val newETag = response.headers["ETag"]
                .takeIf { it?.isNotEmpty() == true } ?: throw SyncYomiException("Missing ETag")

            val byteArray = response.body

            return try {
                val backup = protoBuf.decodeFromByteArray(Backup.serializer(), byteArray)
                return Pair(SyncData(backup = backup), newETag)
            } catch (e: SerializationException) {
                // Unreadable remote data must never be treated as empty:
                // that path pushes the local library over the server copy.
                throw SyncYomiException("Remote sync data unreadable; not overwriting", cause = e)
            }
        } else {
            logcat(LogPriority.ERROR) { "SyncError: ${response.text()}" }
            notifier.showSyncError("Failed to download sync data: ${response.preview()}")
            throw SyncYomiException("Failed to download sync data: ${response.preview()}", response.code)
        }
    }

    /** Returns the HTTP status of the push; 200 when there was nothing to push. */
    private suspend fun pushSyncData(syncData: SyncData, eTag: String): Int {
        val backup = syncData.backup ?: return HttpStatus.SC_OK

        val body = BackupRequestBody(backup, protoBuf, gzip = true)
        if (body.metaBytes.isEmpty() && backup.backupManga.isEmpty()) {
            throw IllegalStateException(context.stringResource(MR.strings.empty_backup_error))
        }

        val response = api.pushContent(body, ifMatch = eTag)

        if (response.isSuccessful) {
            val newETag = response.headers["ETag"]
                .takeIf { it?.isNotEmpty() == true } ?: throw SyncYomiException("Missing ETag")
            syncPreferences.lastSyncEtag.set(newETag)
            logcat(LogPriority.DEBUG) { "SyncYomi sync completed" }
            return response.code
        } else if (response.code == HttpStatus.SC_PRECONDITION_FAILED) {
            // other clients updated remote data, will try next time
            logcat(LogPriority.DEBUG) { "SyncYomi sync failed with 412" }
            return response.code
        } else {
            logcat(LogPriority.ERROR) { "SyncError: ${response.text()}" }
            notifier.showSyncError("Failed to upload sync data: ${response.preview()}")
            return response.code
        }
    }

    /**
     * Telemetry for the user's own server; never on the sync's critical
     * path. A slow event endpoint must not delay the sync or make it
     * uncancellable, and the message is a fixed label, never a raw error
     * that can carry a response preview or the server address.
     */
    private fun reportSyncEvent(event: SyncEventStatus, message: String? = null) {
        val safeMessage = message?.let { syncEventMessage(it) }
        eventScope.launch {
            try {
                val bodyObj = SyncEvent(
                    event = event,
                    deviceId = syncPreferences.uniqueDeviceID(),
                    deviceName = Build.MODEL,
                    message = safeMessage,
                )
                api.postEvent(json.encodeToString(SyncEvent.serializer(), bodyObj))
            } catch (e: Exception) {
                logcat(LogPriority.ERROR) { "Failed to report sync event: ${e.message}" }
            }
        }
    }

    private companion object {
        val eventScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/** Only fixed labels reach the server; anything else becomes its kind. */
internal fun syncEventMessage(message: String): String {
    // SY -->
    RustWave4.syncEventMessage(message)?.let { return it }
    // SY <--
    return when {
        message == "Failed to push sync data" || message == "OutOfMemoryError" -> message
        message.startsWith("Server answered ") -> message.take(24)
        else -> "Sync failed"
    }
}
