package eu.kanade.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.service.SourcePreferences
import exh.source.BlacklistedSources
import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import mihon.domain.extension.model.ContentWarning
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Pins
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.repository.SourceRepository
import tachiyomi.source.local.isLocal

@Inject
class GetEnabledSources(
    private val repository: SourceRepository,
    private val preferences: SourcePreferences,
) {

    fun subscribe(): Flow<List<Source>> {
        return combine(
            preferences.pinnedSources.changes(),
            combine(
                preferences.enabledLanguages.changes(),
                preferences.disabledSources.changes(),
                preferences.lastUsedSource.changes(),
            ) { a, b, c -> Triple(a, b, c) },
            // SY -->
            combine(
                preferences.dataSaverExcludedSources.changes(),
                preferences.enabledContentWarnings.changes(),
            ) { a, b -> a to b },
            // SY <--
            repository.getSources(),
        ) {
                pinnedSourceIds,
                (enabledLanguages, disabledSources, lastUsedSource),
                /* SY --> */
                (excludedFromDataSaver, enabledContentWarnings),
                /* SY <-- */
                sources,
            ->

            sources
                .filter { it.lang in enabledLanguages || it.isLocal() }
                .filterNot {
                    it.id.toString() in disabledSources || it.id in BlacklistedSources.HIDDEN_SOURCES ||
                        // Built-in E-Hentai is NSFW: hiding NSFW hides it too.
                        (
                            ContentWarning.NSFW !in enabledContentWarnings &&
                                (it.id == EH_SOURCE_ID || it.id == EXH_SOURCE_ID)
                            )
                }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
                .flatMap {
                    val flag = if ("${it.id}" in pinnedSourceIds) Pins.pinned else Pins.unpinned
                    val source = it.copy(
                        pin = flag,
                        /* SY --> */
                        isExcludedFromDataSaver = it.id.toString() in excludedFromDataSaver,
                        /* SY <-- */
                    )
                    val toFlatten = mutableListOf(source)
                    if (source.id == lastUsedSource) {
                        toFlatten.add(source.copy(isUsedLast = true, pin = source.pin - Pin.Actual))
                    }
                    toFlatten
                }
        }
            .distinctUntilChanged()
    }
}
