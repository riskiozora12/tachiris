package eu.kanade.tachiyomi.data.backup.restore.restorers

import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.NewCategory
import tachiyomi.domain.category.model.SyncedCategory
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.library.service.LibraryPreferences

@AssistedInject
class CategoriesRestorer(
// SY -->
    @Assisted private val isSync: Boolean,
    private val categoryRepository: CategoryRepository,
    // SY <--
    private val getCategories: GetCategories,
    private val libraryPreferences: LibraryPreferences,
) {
    // SY -->
    @AssistedFactory
    fun interface Factory {
        fun create(isSync: Boolean): CategoriesRestorer
    }
    // SY <--

    suspend operator fun invoke(backupCategories: List<BackupCategory>) {
        if (backupCategories.isEmpty()) return

        // KLIB-NEW-04: system/Default entry carries only sort flags
        val systemEntry = backupCategories.firstOrNull { it.id == 0L && it.order == -1L }
        if (systemEntry != null) {
            categoryRepository.updateFlags(categoryId = 0L, flags = systemEntry.flags)
        }
        val userCategories = backupCategories.filterNot { it === systemEntry }
        if (userCategories.isEmpty()) return

        val dbCategories = getCategories.await()

        // SY -->
        if (isSync) {
            try {
                // KLIB-NEW-03: per-category sort off locally -> synced flags must not
                // silently turn it on; keep local flags (global sort for new ones).
                val perCategorySort = libraryPreferences.categorizedDisplaySettings.get()
                val localFlagsByUid = dbCategories.associate { it.uid to it.flags }
                val localFlagsByName = dbCategories.associate { it.name to it.flags }
                val globalFlags = libraryPreferences.sortingMode.get().flag
                categoryRepository.applySynced(
                    userCategories.map {
                        SyncedCategory(
                            name = it.name,
                            order = it.order,
                            flags = if (perCategorySort) {
                                it.flags
                            } else {
                                localFlagsByUid[it.uid] ?: localFlagsByName[it.name] ?: globalFlags
                            },
                            version = it.version,
                            uid = it.uid,
                            lastModifiedAt = it.lastModifiedAt,
                        )
                    },
                )
            } finally {
                categoryRepository.resetIsSyncing()
            }
            return
        }
        // SY <--

        val dbByName = dbCategories.associateBy { it.name.lowercase() }

        // BK18-06: duplicate name/order in the file collapses to the first.
        val newCategories = userCategories
            .distinctBy { it.name.lowercase() }
            .distinctBy { it.order }
            .filter { it.name.lowercase() !in dbByName }
            .sortedBy { it.order }
        categoryRepository.insertAll(newCategories.map { NewCategory(name = it.name, flags = it.flags) })

        // Existing categories take the backup's flags and order too (P21-BK-04),
        // matching what source-category restore already does.
        val afterInsert = getCategories.await().filterNot { it.isSystemCategory }
        val afterByName = afterInsert.associateBy { it.name.lowercase() }
        backupCategories.forEach { backup ->
            afterByName[backup.name.lowercase()]?.let { existing ->
                if (existing.flags != backup.flags) {
                    categoryRepository.updateFlags(existing.id, backup.flags)
                }
            }
        }
        val orderedIds = backupCategories.sortedBy { it.order }
            .mapNotNull { afterByName[it.name.lowercase()]?.id }
        if (orderedIds.isNotEmpty()) {
            val rest = afterInsert.map { it.id }.filterNot { it in orderedIds }
            categoryRepository.updateAllOrders(orderedIds + rest)
        }

        val flags = buildSet {
            dbCategories.mapTo(this) { it.flags }
            newCategories.mapTo(this) { it.flags }
        }
        libraryPreferences.categorizedDisplaySettings.set(flags.size > 1)
    }
}
