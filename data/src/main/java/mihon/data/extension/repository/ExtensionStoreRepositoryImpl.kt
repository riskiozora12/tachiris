package mihon.data.extension.repository

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.extension.model.Extension
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.supervisorScope
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.data.extension.service.ExtensionStoreService
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.repository.ExtensionFetchResult
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.data.subscribeToOne
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ExtensionStoreRepositoryImpl(
    @AppCoroutineScope scope: CoroutineScope,
    private val service: ExtensionStoreService,
    private val database: Database,
) : ExtensionStoreRepository {

    private val stores = database.extension_storeQueries.getAll(::extensionStoreMapper)
        .subscribeToList()
        .catch {
            logcat(LogPriority.ERROR, it) { "Failed to query extension stores" }
            emit(emptyList())
        }
        .shareIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(
                stopTimeout = 5.seconds,
                replayExpiration = Duration.ZERO,
            ),
            replay = 1,
        )

    override suspend fun insert(indexUrl: String): Result<Unit> {
        // SY -->
        // Re-adding a store that is already known must not quietly swap
        // its signing key either; removing it first is the confirmation.
        return service.fetch(indexUrl).mapCatching { fetched ->
            val existing = getAll().firstOrNull { it.indexUrl == fetched.indexUrl }
            val rejection = existing?.refreshRejection(fetched)
            check(rejection == null) {
                "Extension store '${fetched.name}' rejected: $rejection. Remove the store first to accept it."
            }
            upsert(fetched)
        }
        // SY <--
    }

    override suspend fun insertFromPreference(indexUrl: String, name: String) {
        database.extension_storeQueries.upsert(
            indexUrl = indexUrl,
            name = name,
            badgeLabel = name,
            signingKey = /* SY --> */ ExtensionStore.NO_SIGNING_KEY /* SY <-- */,
            contactWebsite = indexUrl,
            contactDiscord = null,
            isLegacy = false,
            extensionListUrl = null,
            iconUrl = null,
        )
    }

    override suspend fun refreshAll(disabledIndexUrls: Set<String>) {
        try {
            val refreshed = stores.first()
                .filterNot { it.indexUrl in disabledIndexUrls }
                .mapNotNull { store ->
                    service.fetch(store.indexUrl)
                        .onFailure {
                            logcat(LogPriority.ERROR, it) {
                                "Failed to refresh extension store '${store.name} (${store.indexUrl})'"
                            }
                        }
                        .getOrNull()
                        // SY -->
                        ?.also { fetched ->
                            // A changed signing key or index URL is never
                            // applied silently: the old store stays, and
                            // removing + re-adding is how the user accepts.
                            store.refreshRejection(fetched)?.let { rejection ->
                                logcat(LogPriority.ERROR) {
                                    "Refusing to refresh extension store '${store.name}': $rejection. " +
                                        "Remove and re-add the store to accept the change."
                                }
                            }
                        }
                        ?.takeIf { store.refreshRejection(it) == null }
                        // SY <--
                        ?.let { store.indexUrl to it }
                }
            database.transaction {
                refreshed.forEach { (indexUrl, store) ->
                    if (!database.extension_storeQueries.contains(indexUrl).awaitAsOne()) {
                        return@forEach
                    }
                    upsert(store)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }

    override suspend fun upsert(store: ExtensionStore) {
        database.extension_storeQueries.upsert(
            indexUrl = store.indexUrl,
            name = store.name,
            badgeLabel = store.badgeLabel,
            signingKey = store.signingKey,
            contactWebsite = store.contact.website,
            contactDiscord = store.contact.discord,
            isLegacy = store.isLegacy,
            extensionListUrl = store.extensionListUrl,
            iconUrl = store.iconUrl,
        )
    }

    // SY -->
    override suspend fun fetchExtensions(disabledIndexUrls: Set<String>): ExtensionFetchResult {
        return supervisorScope {
            val results = database.extension_storeQueries.getAll(::extensionStoreMapper).awaitAsList()
                .filterNot { it.indexUrl in disabledIndexUrls }
                .map { store ->
                    async {
                        store to service.getExtensions(store).onFailure {
                            if (it is CancellationException) throw it
                            this@ExtensionStoreRepositoryImpl.logcat(LogPriority.ERROR, it) {
                                "Failed to fetch extensions for store '${store.name} (${store.indexUrl})'"
                            }
                        }
                    }
                }
                .awaitAll()
            ExtensionFetchResult(
                extensions = results.flatMap { (_, result) -> result.getOrDefault(emptyList()) },
                failedStores = results.filter { (_, result) -> result.isFailure }.map { it.first },
            )
        }
    }
    // SY <--

    override suspend fun getAll(): List<ExtensionStore> {
        return database.extension_storeQueries.getAll(::extensionStoreMapper).awaitAsList()
    }

    override fun getAllAsFlow(): Flow<List<ExtensionStore>> {
        return stores
    }

    override fun getCountAsFlow(): Flow<Long> {
        return database.extension_storeQueries
            .getCount()
            .subscribeToOne()
    }

    override suspend fun remove(indexUrl: String) {
        database.extension_storeQueries.delete(indexUrl)
    }

    private fun extensionStoreMapper(
        indexUrl: String,
        name: String,
        badgeLabel: String,
        signingKey: String,
        contactWebsite: String,
        contactDiscord: String?,
        isLegacy: Boolean,
        extensionListUrl: String?,
        iconUrl: String?,
    ): ExtensionStore = ExtensionStore(
        indexUrl = indexUrl,
        name = name,
        badgeLabel = badgeLabel,
        signingKey = signingKey,
        contact = ExtensionStore.Contact(
            website = contactWebsite,
            discord = contactDiscord,
        ),
        isLegacy = isLegacy,
        extensionListUrl = extensionListUrl,
        iconUrl = iconUrl,
    )
}
