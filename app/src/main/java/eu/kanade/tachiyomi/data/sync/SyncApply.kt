package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences

/**
 * SY-specific file
 */
internal enum class ApplyOutcome(val isSettled: Boolean) {
    NOTHING_TO_APPLY(true),
    APPLIED(true),
    RESTORE_FAILED(false),
    NOT_WRITTEN(false),
}

/**
 * A server that merges answers with every category of a manga, so none means it has none. A backup merged on the device,
 * and a server that cannot keep the fields an upload leaves out, also have none for a manga last uploaded by a device
 * that does not sync categories.
 */
internal fun answerListsEveryMangaCategory(
    protocolV2: Boolean,
    syncsCategories: Boolean,
    serverFeatures: Set<String>,
    serverKnownFieldKinds: Set<String>,
): Boolean =
    protocolV2 &&
        syncsCategories &&
        FEATURE_ONLY_LISTED_CATEGORIES_CLEAR in serverFeatures &&
        KNOWN_FIELDS_KIND_MANGA in serverKnownFieldKinds

// SY --> P11-102: the same guarantee as categories, for tracking / excluded scanlators /
// merged entries: only a merging server that keeps unstated fields answers with the whole list,
// so only then does absence mean the other device deleted the row.
internal fun answerListsEveryMangaPart(
    protocolV2: Boolean,
    serverFeatures: Set<String>,
    serverKnownFieldKinds: Set<String>,
): Boolean =
    protocolV2 &&
        FEATURE_ONLY_LISTED_CATEGORIES_CLEAR in serverFeatures &&
        KNOWN_FIELDS_KIND_MANGA in serverKnownFieldKinds
// SY <--

internal fun SyncPreferences.recordUnappliedMergeAnswer(cursor: Long) {
    fullSyncRequested.set(true)
    syncCursor.set(cursor)
}

/** The record is written first: a sync cut short in between stays flagged for a full sync, which settles it again. */
internal fun SyncPreferences.settleMergeAnswer(outcome: ApplyOutcome, fullRequested: Boolean, settings: SettingsRecord? = null) {
    if (!outcome.isSettled) return
    settings?.let(::setSyncedSettings)
    fullSyncRequested.set(fullRequested)
}

/** Section names owed a full sync because their delta arrived while disabled (P21-SYNC-01). */
internal fun unappliedSections(
    backup: eu.kanade.tachiyomi.data.backup.models.Backup,
    options: eu.kanade.domain.sync.models.SyncSettings,
    plan: DeletionPlan?,
): Set<String> = buildSet {
    if (!options.libraryEntries && backup.backupManga.isNotEmpty()) add("libraryEntries")
    if (backup.backupManga.isNotEmpty()) {
        if (!options.chapters && backup.backupManga.any { it.chapters.isNotEmpty() }) add("chapters")
        if (!options.tracking && backup.backupManga.any { it.tracking.isNotEmpty() }) add("tracking")
        if (!options.history && backup.backupManga.any { it.history.isNotEmpty() }) add("history")
        if (!options.categories && backup.backupManga.any { it.categories.isNotEmpty() }) add("categories")
        if (!options.customInfo && backup.backupManga.any { it.flatMetadata != null || it.customStatus != 0 }) {
            add("customInfo")
        }
        if (!options.readEntries && backup.backupManga.any { m -> m.chapters.any { it.read } }) add("readEntries")
    }
    if (!options.categories && backup.backupCategories.isNotEmpty()) add("categories")
    if (!options.appSettings && backup.backupPreferences.isNotEmpty()) add("appSettings")
    if (!options.sourceSettings && backup.backupSourcePreferences.isNotEmpty()) add("sourceSettings")
    if (!options.extensionStores && backup.backupExtensionStores.isNotEmpty()) add("extensionStores")
    if (!options.savedSearches && backup.backupSavedSearches.isNotEmpty()) add("savedSearches")
    if (!options.sourceCategories && (backup.backupSourceCategories.isNotEmpty() || backup.items.isNotEmpty())) {
        add("sourceCategories")
    }
    if (plan != null) {
        if (!options.libraryEntries && plan.manga.isNotEmpty()) add("libraryEntries")
        if (!options.chapters && plan.chapters.isNotEmpty()) add("chapters")
        if (!options.history && plan.history.isNotEmpty()) add("history")
        if (!options.categories && plan.categories.isNotEmpty()) add("categories")
        if (!options.sourceCategories && plan.sourceCategories.isNotEmpty()) add("sourceCategories")
        plan.skippedKinds.forEach { add("unknown:$it") }
        if (plan.unreadable > 0) add("unknown:unreadable")
    }
}

internal fun syncSectionEnabled(section: String, options: eu.kanade.domain.sync.models.SyncSettings): Boolean =
    when (section) {
        "libraryEntries" -> options.libraryEntries
        "categories" -> options.categories
        "chapters" -> options.chapters
        "tracking" -> options.tracking
        "history" -> options.history
        "appSettings" -> options.appSettings
        "extensionStores" -> options.extensionStores
        "sourceSettings" -> options.sourceSettings
        "customInfo" -> options.customInfo
        "readEntries" -> options.readEntries
        "savedSearches" -> options.savedSearches
        "sourceCategories" -> options.sourceCategories
        else -> false
    }
