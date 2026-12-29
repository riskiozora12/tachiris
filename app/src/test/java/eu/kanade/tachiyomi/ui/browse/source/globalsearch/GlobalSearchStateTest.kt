package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class GlobalSearchStateTest {

    // GS-N1: default PinnedOnly with no pins searched zero sources and the
    // recent-search chips made it look like the search never ran.
    @Test
    fun `initial filter is All when nothing is pinned and no choice was saved`() {
        resolveInitialSourceFilter(saved = null, hasPinnedSources = false) shouldBe SourceFilter.All
        resolveInitialSourceFilter(saved = "", hasPinnedSources = false) shouldBe SourceFilter.All
    }

    @Test
    fun `initial filter stays PinnedOnly when pins exist and no choice was saved`() {
        resolveInitialSourceFilter(saved = null, hasPinnedSources = true) shouldBe SourceFilter.PinnedOnly
    }

    @Test
    fun `saved filter choice wins over pin presence`() {
        resolveInitialSourceFilter(saved = "All", hasPinnedSources = true) shouldBe SourceFilter.All
        resolveInitialSourceFilter(saved = "PinnedOnly", hasPinnedSources = false) shouldBe SourceFilter.PinnedOnly
        resolveInitialSourceFilter(saved = "garbage", hasPinnedSources = false) shouldBe SourceFilter.All
    }

    @Test
    fun `zero sources after a pinned-only search is an explicit empty state`() {
        globalSearchEmptyState(
            hasSearched = true,
            isSearching = false,
            itemCount = 0,
            filteredItemCount = 0,
            progress = 0,
            total = 0,
            sourceFilter = SourceFilter.PinnedOnly,
            hasNarrowingFilter = false,
        ) shouldBe GlobalSearchEmpty.NoPinnedSources
    }

    @Test
    fun `zero sources with extension or category filter says filters match nothing`() {
        globalSearchEmptyState(
            hasSearched = true,
            isSearching = false,
            itemCount = 0,
            filteredItemCount = 0,
            progress = 0,
            total = 0,
            sourceFilter = SourceFilter.All,
            hasNarrowingFilter = true,
        ) shouldBe GlobalSearchEmpty.NoMatchingSources
    }

    @Test
    fun `no empty state before searching or while searching`() {
        globalSearchEmptyState(
            hasSearched = false,
            isSearching = false,
            itemCount = 0,
            filteredItemCount = 0,
            progress = 0,
            total = 0,
            sourceFilter = SourceFilter.PinnedOnly,
            hasNarrowingFilter = false,
        ) shouldBe GlobalSearchEmpty.None
        globalSearchEmptyState(
            hasSearched = true,
            isSearching = true,
            itemCount = 0,
            filteredItemCount = 0,
            progress = 0,
            total = 0,
            sourceFilter = SourceFilter.All,
            hasNarrowingFilter = false,
        ) shouldBe GlobalSearchEmpty.None
    }

    @Test
    fun `has-results filter hiding every finished source is a no-results state`() {
        globalSearchEmptyState(
            hasSearched = true,
            isSearching = false,
            itemCount = 3,
            filteredItemCount = 0,
            progress = 3,
            total = 3,
            sourceFilter = SourceFilter.All,
            hasNarrowingFilter = false,
        ) shouldBe GlobalSearchEmpty.NoResults
        // Still loading: not a verdict yet.
        globalSearchEmptyState(
            hasSearched = true,
            isSearching = true,
            itemCount = 3,
            filteredItemCount = 0,
            progress = 1,
            total = 3,
            sourceFilter = SourceFilter.All,
            hasNarrowingFilter = false,
        ) shouldBe GlobalSearchEmpty.None
    }

    // GS-N2: extension and category filters must intersect, not override.
    @Test
    fun `extension and category filters intersect`() {
        val sources = listOf(1L, 2L, 3L, 4L)
        filterSearchSources(
            sources = sources,
            extensionSourceIds = setOf(1L, 2L, 3L),
            categorySourceIds = setOf(2L, 3L, 4L),
            idOf = { it },
        ) shouldBe listOf(2L, 3L)
        filterSearchSources(
            sources = sources,
            extensionSourceIds = setOf(1L),
            categorySourceIds = null,
            idOf = { it },
        ) shouldBe listOf(1L)
        filterSearchSources(
            sources = sources,
            extensionSourceIds = null,
            categorySourceIds = null,
            idOf = { it },
        ) shouldBe sources
        filterSearchSources(
            sources = sources,
            extensionSourceIds = emptySet(),
            categorySourceIds = null,
            idOf = { it },
        ) shouldBe emptyList()
    }
}
