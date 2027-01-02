package eu.kanade.tachiyomi.data.backup

// SY -->
/** One automatic backup shown on the restore screen. */
data class AutomaticBackupEntry(
    val uri: String,
    val name: String,
    val sizeBytes: Long,
    val lastModified: Long,
)

/**
 * Pure filter/sort for the automatic-backup listing: only real backup files
 * (non-empty, .tachibk or .tachibk.enc), newest first, duplicates by name
 * collapsed (the same file can be visible through two directories).
 */
fun automaticBackupEntries(
    candidates: List<AutomaticBackupEntry>,
): List<AutomaticBackupEntry> {
    return candidates
        .filter {
            it.sizeBytes > 0 &&
                (it.name.endsWith(".tachibk") || it.name.endsWith(".tachibk.enc"))
        }
        .distinctBy { it.name }
        .sortedWith(compareByDescending<AutomaticBackupEntry> { it.lastModified }.thenByDescending { it.name })
}
// SY <--
