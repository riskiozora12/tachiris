package eu.kanade.tachiyomi.ui.library

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.manga.model.MangaStatus

class LibraryStatusGroupOrderTest {

    @Test
    fun `every status has a distinct group order`() {
        val orders = MangaStatus.entries.map { libraryStatusGroupOrder(it) }
        orders.distinct().size shouldBe MangaStatus.entries.size
    }

    @Test
    fun `same-order groups do not overwrite each other in the sorted map`() {
        // CATLIB-01 regression: Unknown/Dropped/Upcoming shared order 7 and
        // the TreeMap kept only one of them, hiding the other manga.
        val groups = MangaStatus.entries.associate { status ->
            Category(
                id = status.code + 1L,
                name = status.name,
                order = libraryStatusGroupOrder(status),
                flags = 0,
            ) to status
        }.toSortedMap(compareBy<Category> { it.order }.thenBy { it.id })

        groups.size shouldBe MangaStatus.entries.size
        groups.values.toSet() shouldBe MangaStatus.entries.toSet()
    }
}
