package mihon.domain.extension.repository

import eu.kanade.tachiyomi.extension.model.Extension
import kotlinx.coroutines.flow.Flow
import mihon.domain.extension.model.ExtensionStore

interface ExtensionStoreRepository {
    suspend fun insert(indexUrl: String): Result<Unit>

    suspend fun insertFromPreference(indexUrl: String, name: String)

    suspend fun upsert(store: ExtensionStore)

    suspend fun refreshAll(disabledIndexUrls: Set<String> = emptySet())

    // SY -->
    suspend fun fetchExtensions(disabledIndexUrls: Set<String> = emptySet()): ExtensionFetchResult
    // SY <--

    suspend fun getAll(): List<ExtensionStore>

    fun getAllAsFlow(): Flow<List<ExtensionStore>>

    fun getCountAsFlow(): Flow<Long>

    suspend fun remove(indexUrl: String)
}

// SY -->

/**
 * Listings from the stores that answered, plus the stores that did not.
 * A dead store is not an empty store: callers must not treat its extensions
 * as gone/obsolete, and must say so instead of showing a silent empty list.
 */
data class ExtensionFetchResult(
    val extensions: List<Extension.Available>,
    val failedStores: List<ExtensionStore>,
) {
    val allFailed: Boolean get() = extensions.isEmpty() && failedStores.isNotEmpty()
}
// SY <--
