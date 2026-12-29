package eu.kanade.domain.source.service

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.source.interactor.SetMigrateSorting
import eu.kanade.tachiyomi.util.system.LocaleHelper
import mihon.domain.extension.model.ContentWarning
import mihon.domain.migration.models.MigrationFlag
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum
import tachiyomi.core.common.preference.getEnumSet
import tachiyomi.core.common.preference.getLongArray
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.manga.model.ContentRating

@Inject
@SingleIn(AppScope::class)
class SourcePreferences(
    preferenceStore: PreferenceStore,
) {

    val sourceDisplayMode: Preference<LibraryDisplayMode> = preferenceStore.getObjectFromString(
        "pref_display_mode_catalogue",
        LibraryDisplayMode.default,
        LibraryDisplayMode.Serializer::serialize,
        LibraryDisplayMode.Serializer::deserialize,
    )

    val enabledLanguages: Preference<Set<String>> = preferenceStore.getStringSet(
        "source_languages",
        LocaleHelper.getDefaultEnabledLanguages(),
    )

    val disabledSources: Preference<Set<String>> = preferenceStore.getStringSet("hidden_catalogues", emptySet())

    val incognitoExtensions: Preference<Set<String>> = preferenceStore.getStringSet("incognito_extensions", emptySet())

    val pinnedSources: Preference<Set<String>> = preferenceStore.getStringSet("pinned_catalogues", emptySet())

    val lastUsedSource: Preference<Long> = preferenceStore.getLong(
        Preference.appStateKey("last_catalogue_source"),
        -1,
    )

    val enabledContentWarnings: Preference<Set<ContentWarning>> = preferenceStore.getEnumSet(
        "enabled_content_warnings",
        setOf(ContentWarning.SAFE, ContentWarning.MIXED, ContentWarning.NSFW),
    )

    val maxContentRating: Preference<ContentRating> = preferenceStore.getEnum(
        "max_content_rating",
        // Mature may contain sexual content, which hiding NSFW extensions asks to keep out
        if (ContentWarning.NSFW in enabledContentWarnings.get()) ContentRating.Adults else ContentRating.Teen,
    )

    val applyContentWarningsToInstalled: Preference<Boolean> = preferenceStore.getBoolean(
        "apply_content_warnings_to_installed",
        true,
    )

    val migrationSortingMode: Preference<SetMigrateSorting.Mode> = preferenceStore.getEnum(
        "pref_migration_sorting",
        SetMigrateSorting.Mode.ALPHABETICAL,
    )

    val migrationSortingDirection: Preference<SetMigrateSorting.Direction> = preferenceStore.getEnum(
        "pref_migration_direction",
        SetMigrateSorting.Direction.ASCENDING,
    )

    val hideInLibraryItems: Preference<Boolean> = preferenceStore.getBoolean("browse_hide_in_library_items", false)

    val extensionRepos: Preference<Set<String>> = preferenceStore.getStringSet("extension_repos", emptySet())

    val extensionUpdatesCount: Preference<Int> = preferenceStore.getInt("ext_updates_count", 0)

    val trustedExtensions: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("trusted_extensions"),
        emptySet(),
    )

    // SY -->

    /** Index URLs of extension stores the user switched off; their catalogs aren't fetched. */
    val disabledExtensionStores: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("disabled_extension_stores"),
        emptySet(),
    )

    /** Whether the built-in extension stores have been seeded once. */
    val seededExtensionStores: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("seeded_extension_stores"),
        false,
    )

    /** Whether the default extension store has been seeded once (added in 1.2.0). */
    val seededOwnExtensionStore: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("seeded_own_extension_store"),
        false,
    )

    /** Whether the 2.0.0 default-store change was applied once. */
    val ownStoreDefaultApplied: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("own_store_default_applied"),
        false,
    )

    /** Consecutive built-in store seeding failures (P22 D22-1 backoff). */
    val storeSeedingFailures: Preference<Int> = preferenceStore.getInt(
        Preference.appStateKey("store_seeding_failures"),
        0,
    )

    /** Last built-in store seeding failure time, epoch millis (P22 D22-1). */
    val storeSeedingLastFailure: Preference<Long> = preferenceStore.getLong(
        Preference.appStateKey("store_seeding_last_failure"),
        0,
    )

    /** Check enabled stores for extension updates in the background and notify. */
    val autoUpdateExtensions: Preference<Boolean> = preferenceStore.getBoolean(
        "auto_update_extensions",
        true,
    )

    val lastExtensionUpdateCheck: Preference<Long> = preferenceStore.getLong(
        Preference.appStateKey("last_extension_update_check"),
        0,
    )

    /** Package names of extensions the user hid from the Extensions tab. */
    val hiddenExtensions: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("hidden_extensions"),
        emptySet(),
    )

    /** Last global-search source filter ("All"/"PinnedOnly"); empty means never chosen. */
    val globalSearchSourceFilter: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("global_search_source_filter"),
        "",
    )

    /** Recent global-search queries, newest first, newline-separated. */
    val recentGlobalSearches: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("recent_global_searches"),
        "",
    )
    // SY <--

    val globalSearchFilterState: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("has_filters_toggle_state"),
        false,
    )

    // SY -->
    val enableSourceBlacklist: Preference<Boolean> = preferenceStore.getBoolean("eh_enable_source_blacklist", true)

    val sourcesTabCategories: Preference<Set<String>> = preferenceStore.getStringSet("sources_tab_categories", mutableSetOf())

    val sourcesTabCategoriesFilter: Preference<Boolean> = preferenceStore.getBoolean("sources_tab_categories_filter", false)

    val sourcesTabShowCategoryCounts: Preference<Boolean> = preferenceStore.getBoolean("sources_tab_category_counts", false)

    val sourcesTabSourcesInCategories: Preference<Set<String>> = preferenceStore.getStringSet("sources_tab_source_categories", mutableSetOf())

    val dataSaver: Preference<DataSaver> = preferenceStore.getEnum("data_saver", DataSaver.NONE)

    val dataSaverIgnoreJpeg: Preference<Boolean> = preferenceStore.getBoolean("ignore_jpeg", false)

    val dataSaverIgnoreGif: Preference<Boolean> = preferenceStore.getBoolean("ignore_gif", true)

    val dataSaverImageQuality: Preference<Int> = preferenceStore.getInt("data_saver_image_quality", 80)

    val dataSaverImageFormatJpeg: Preference<Boolean> = preferenceStore.getBoolean("data_saver_image_format_jpeg", false)

    val dataSaverServer: Preference<String> = preferenceStore.getString("data_saver_server", "")

    val dataSaverImagorServer: Preference<String> = preferenceStore.getString("data_saver_imagor_server", "")

    val dataSaverColorBW: Preference<Boolean> = preferenceStore.getBoolean("data_saver_color_bw", false)

    val dataSaverExcludedSources: Preference<Set<String>> = preferenceStore.getStringSet("data_saver_excluded", emptySet())

    val dataSaverDownloader: Preference<Boolean> = preferenceStore.getBoolean("data_saver_downloader", true)

    enum class DataSaver {
        NONE,
        BANDWIDTH_HERO,
        WSRV_NL,
        IMAGOR,
    }

    val allowLocalSourceHiddenFolders: Preference<Boolean> = preferenceStore.getBoolean("allow_local_source_hidden_folders", false)

    val preferredMangaDexId: Preference<String> = preferenceStore.getString("preferred_mangaDex_id", "0")

    val mangadexSyncToLibraryIndexes: Preference<Set<String>> = preferenceStore.getStringSet(
        "pref_mangadex_sync_to_library_indexes",
        emptySet(),
    )

    val recommendationSearchFlags: Preference<Int> = preferenceStore.getInt("rec_search_flags", Int.MAX_VALUE)
    // SY <--

    val migrationSources: Preference<List<Long>> = preferenceStore.getLongArray("migration_sources", emptyList())

    val migrationFlags: Preference<Set<MigrationFlag>> = preferenceStore.getObjectFromInt(
        key = "migration_flags",
        defaultValue = MigrationFlag.entries.toSet(),
        serializer = { MigrationFlag.toBit(it) },
        deserializer = { value: Int -> MigrationFlag.fromBit(value) },
    )

    val migrationDeepSearchMode: Preference<Boolean> = preferenceStore.getBoolean("migration_deep_search", false)

    val migrationPrioritizeByChapters: Preference<Boolean> = preferenceStore.getBoolean(
        "migration_prioritize_by_chapters",
        false,
    )

    val migrationHideUnmatched: Preference<Boolean> = preferenceStore.getBoolean("migration_hide_unmatched", false)

    val migrationHideWithoutUpdates: Preference<Boolean> = preferenceStore.getBoolean(
        "migration_hide_without_updates",
        false,
    )
}
