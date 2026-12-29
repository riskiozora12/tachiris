package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

@Inject
class GetIncognitoState(
    private val basePreferences: BasePreferences,
    private val sourcePreferences: SourcePreferences,
    private val extensionManager: ExtensionManager,
) {
    suspend fun await(sourceId: Long?): Boolean {
        if (basePreferences.incognitoMode.get()) return true
        if (sourceId == null) return false
        val extensionPackage = extensionManager.getExtensionPackage(sourceId) ?: return false

        return extensionPackage in sourcePreferences.incognitoExtensions.get()
    }

    // SY -->

    /**
     * The subset of [sourceIds] that is incognito, checking each source's own
     * extension. A merged entry's chapters come from its constituents, so the
     * merged source id itself never matches a per-extension setting.
     */
    suspend fun awaitIncognitoSources(sourceIds: Collection<Long>): Set<Long> {
        if (basePreferences.incognitoMode.get()) return sourceIds.toSet()
        val incognitoExtensions = sourcePreferences.incognitoExtensions.get()
        if (incognitoExtensions.isEmpty()) return emptySet()
        return sourceIds.filterTo(mutableSetOf()) { sourceId ->
            extensionManager.getExtensionPackage(sourceId) in incognitoExtensions
        }
    }
    // SY <--

    fun subscribe(sourceId: Long?): Flow<Boolean> {
        if (sourceId == null) return basePreferences.incognitoMode.changes()

        return combine(
            basePreferences.incognitoMode.changes(),
            sourcePreferences.incognitoExtensions.changes(),
            extensionManager.getExtensionPackageAsFlow(sourceId),
        ) { incognito, incognitoExtensions, extensionPackage ->
            incognito || (extensionPackage in incognitoExtensions)
        }
            .distinctUntilChanged()
    }
}
