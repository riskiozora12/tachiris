package tachiyomi.domain.category.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.library.model.LibraryGroup
import tachiyomi.domain.library.model.LibrarySort
import tachiyomi.domain.library.model.plus
import tachiyomi.domain.library.service.LibraryPreferences
import kotlin.random.Random

@Inject
class SetSortModeForCategory(
    private val preferences: LibraryPreferences,
    private val categoryRepository: CategoryRepository,
) {

    suspend fun await(categoryId: Long?, type: LibrarySort.Type, direction: LibrarySort.Direction) {
        // SY -->
        if (preferences.groupLibraryBy.get() != LibraryGroup.BY_DEFAULT) {
            if (type == LibrarySort.Type.Random) {
                preferences.randomSortSeed.set(Random.nextInt())
            }
            preferences.sortingMode.set(LibrarySort(type, direction))
            return
        }
        // SY <--
        val category = categoryId?.let { categoryRepository.get(it) }
        // KLIB-NEW-06: stale category id must not fall through to global sort
        if (categoryId != null && category == null) return
        val flags = (category?.flags ?: 0) + type + direction
        if (type == LibrarySort.Type.Random) {
            preferences.randomSortSeed.set(Random.nextInt())
        }
        // The global sort always tracks the last chosen sort. Leaving it
        // stale while per-category sort was on made new categories and a
        // per-category reset inherit a sort the user no longer used, and
        // grouped library views sort by the global value.
        preferences.sortingMode.set(LibrarySort(type, direction))
        if (category != null && preferences.categorizedDisplaySettings.get()) {
            categoryRepository.updateFlags(categoryId = category.id, flags = flags)
        } else {
            categoryRepository.updateAllFlags(flags)
        }
    }

    suspend fun await(
        category: Category?,
        type: LibrarySort.Type,
        direction: LibrarySort.Direction,
    ) {
        await(category?.id, type, direction)
    }
}
