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
        var entryCount = 0
        val backup = try {
            // Decode every entry in full (P21-BK-05): "valid" must mean restorable,
            // not just that the tracking field of each entry parses.
            val metadata = backupDecoder.decodeMetadata(uri, BackupManga.serializer(), password = password) { manga ->
                manga.tracking.mapTo(trackerIds) { it.syncId }
            }
            entryCount = metadata.entryCount
            metadata.backup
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
            .map { id ->
                val tracker = trackerManager.get(id.toLong())
                when {
                    // Unknown trackers are warned about, not silently orphaned (P21-BK-06).
                    tracker == null -> "Unknown tracker ($id)"
                    !tracker.isLoggedIn -> tracker.name
                    else -> null
                }
            }
            .filterNotNull()
            .sorted()

        val summary = buildString {
            appendLine("Manga entries: $entryCount")
            appendLine("Categories: ${backup.backupCategories.size}")
            appendLine("Sources: ${backup.backupSources.size}")
            appendLine("App settings: ${backup.backupPreferences.size}")
            appendLine("Source settings: ${backup.backupSourcePreferences.size}")
            appendLine("Extension stores: ${backup.backupExtensionStores.size}")
            if (backup.backupExtensionStores.isNotEmpty()) {
                appendLine(backup.backupExtensionStores.joinToString("\n") { "- ${it.name} (${it.indexUrl})" })
            }
            appendLine("Saved searches: ${backup.backupSavedSearches.size}")
            append("Source categories: ${backup.backupSourceCategories.size}")
        }
        return Results(missingSources, missingTrackers, summary)
    }

    data class Results(
        val missingSources: List<String>,
        val missingTrackers: List<String>,
        val summary: String = "",
    )
}
