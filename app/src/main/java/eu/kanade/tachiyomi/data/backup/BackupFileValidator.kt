package eu.kanade.tachiyomi.data.backup

import android.net.Uri
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.track.TrackerManager
import tachiyomi.domain.source.service.SourceManager

@Inject
class BackupFileValidator(
    private val sourceManager: SourceManager,
    private val trackerManager: TrackerManager,
    private val backupDecoder: BackupDecoder,
) {

    /**
     * Checks for critical backup file data.
     *
     * @return List of missing sources or missing trackers.
     */
    suspend fun validate(uri: Uri, /* SY --> */ password: CharArray? = null /* SY <-- */): Results {
        val trackerIds = mutableSetOf<Int>()
        val backup = try {
            // SY -->
            // Decode entries in full, not just tracking: corrupt chapters or
            // history must be rejected here, before a restore starts.
            backupDecoder.decodeMetadata(uri, BackupManga.serializer(), password = password) { manga ->
                // SY <--
                manga.tracking.mapTo(trackerIds) { it.syncId }
            }.backup
        } catch (e: Exception) {
            // SY -->
            // Keep the honest password errors unwrapped for the UI
            if (e is WrongBackupPasswordException || e is EncryptedBackupException) throw e
            // SY <--
            throw IllegalStateException(e)
        }

        val sources = backup.backupSources.associate { it.sourceId to it.name }
        val missingSources = sources
            .filterKeys { sourceManager.get(it) == null }
            .map { (id, name) ->
                // Some backups store the id as the name, and sources without a stub were backed up with no name
                if (name.isBlank() || name.toLongOrNull() != null) {
                    sourceManager.getOrStub(id).toString()
                } else {
                    name
                }
            }
            .distinct()
            .sorted()

        val missingTrackers = trackerIds
            .mapNotNull { trackerManager.get(it.toLong()) }
            .filter { !it.isLoggedIn }
            .map { it.name }
            .sorted()

        return Results(missingSources, missingTrackers)
    }

    data class Results(
        val missingSources: List<String>,
        val missingTrackers: List<String>,
    )
}
