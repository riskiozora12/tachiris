package tachiyomi.domain.category.interactor

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.NewCategory
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.library.model.LibraryGroup
import tachiyomi.domain.library.model.LibrarySort
import tachiyomi.domain.library.model.sort
import tachiyomi.domain.library.service.LibraryPreferences

class SetSortModeForCategoryTest {

    private fun preferences(): LibraryPreferences = LibraryPreferences(InMemoryPreferenceStore())

    // CAT2-01: with per-category sort on, the global sort stayed stale, so a
    // new category and a reset both inherited a sort the user no longer used.
    @Test
    fun `per-category sort also becomes the global sort`() = runTest {
        val preferences = preferences()
        preferences.categorizedDisplaySettings.set(true)
        preferences.sortingMode.set(LibrarySort(LibrarySort.Type.Alphabetical, LibrarySort.Direction.Ascending))

        val category = Category(id = 7, name = "Reading", order = 0, flags = 0)
        var updatedFlags: Long? = null
        val repository = mockk<CategoryRepository>()
        coEvery { repository.get(7) } returns category
        coEvery { repository.updateFlags(7, any()) } answers { updatedFlags = secondArg() }

        SetSortModeForCategory(preferences, repository).await(
            categoryId = 7,
            type = LibrarySort.Type.UnreadCount,
            direction = LibrarySort.Direction.Descending,
        )

        preferences.sortingMode.get() shouldBe
            LibrarySort(LibrarySort.Type.UnreadCount, LibrarySort.Direction.Descending)
        Category(id = 7, name = "Reading", order = 0, flags = updatedFlags!!).sort shouldBe
            LibrarySort(LibrarySort.Type.UnreadCount, LibrarySort.Direction.Descending)
    }

    @Test
    fun `grouped library sort updates only the global sort`() = runTest {
        val preferences = preferences()
        preferences.groupLibraryBy.set(LibraryGroup.BY_SOURCE)
        val repository = mockk<CategoryRepository>()

        SetSortModeForCategory(preferences, repository).await(
            categoryId = 7,
            type = LibrarySort.Type.LastRead,
            direction = LibrarySort.Direction.Ascending,
        )

        preferences.sortingMode.get() shouldBe
            LibrarySort(LibrarySort.Type.LastRead, LibrarySort.Direction.Ascending)
    }

    @Test
    fun `new category inherits the most recently chosen sort`() = runTest {
        val preferences = preferences()
        preferences.categorizedDisplaySettings.set(true)
        preferences.sortingMode.set(LibrarySort(LibrarySort.Type.Alphabetical, LibrarySort.Direction.Ascending))

        val existing = Category(id = 7, name = "Reading", order = 0, flags = 0)
        val repository = mockk<CategoryRepository>()
        coEvery { repository.get(7) } returns existing
        coEvery { repository.updateFlags(7, any()) } returns Unit
        SetSortModeForCategory(preferences, repository).await(
            categoryId = 7,
            type = LibrarySort.Type.DateAdded,
            direction = LibrarySort.Direction.Descending,
        )

        var insertedFlags: Long? = null
        coEvery { repository.insert(any()) } answers { insertedFlags = firstArg<NewCategory>().flags }
        coEvery { repository.getAll() } returns listOf(existing)

        CreateCategoryWithName(repository, preferences).await("New")

        Category(id = 8, name = "New", order = 1, flags = insertedFlags!!).sort shouldBe
            LibrarySort(LibrarySort.Type.DateAdded, LibrarySort.Direction.Descending)
    }
}
