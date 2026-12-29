package exh.smartsearch

import mihon.feature.migration.list.search.BaseSmartSearchEngine
import rustanything.TachirisRsNative
import tachiyomi.core.common.util.system.RustNative
import tachiyomi.domain.library.model.LibraryManga

/**
 * SY-specific file
 */
class SmartLibrarySearchEngine(
    extraSearchParams: String? = null,
) : BaseSmartSearchEngine<LibraryManga>(extraSearchParams, 0.7) {

    private val noExtraSearchParams = extraSearchParams == null

    override fun getTitle(result: LibraryManga) = result.manga.ogTitle

    suspend fun smartSearch(library: List<LibraryManga>, title: String): LibraryManga? {
        // SY -->
        if (noExtraSearchParams) {
            smartSearchNative(library, title)?.let { return it }
        }
        // SY <--
        return deepSearch(
            { query ->
                library.filter { it.manga.ogTitle.contains(query, true) }
            },
            title,
        )
    }

    // SY -->

    /**
     * The whole smart search in one Rust call (rust/tachiris): title cleaning, the query
     * variants, the library filter and the normalized Levenshtein ranking, so the
     * per-candidate work never runs in Kotlin. Falls back to [deepSearch] when the
     * library is unavailable or the call fails.
     */
    private fun smartSearchNative(library: List<LibraryManga>, title: String): LibraryManga? {
        val titles = Array(library.size) { i -> library[i].manga.ogTitle }
        val index = RustNative.bridge { slot ->
            val idx = TachirisRsNative.n_smartLibrarySearch(title, titles, 0.7, slot)
            if (idx == -2) error("smart search failed")
            idx
        } ?: return null
        return if (index >= 0) library.getOrNull(index) else null
    }
    // SY <--
}
