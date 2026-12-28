package eu.kanade.domain.extension.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.util.system.LocaleHelper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

@Inject
class GetExtensionLanguages(
    private val preferences: SourcePreferences,
    private val extensionManager: ExtensionManager,
) {
    fun subscribe(): Flow<List<String>> {
        return combine(
            preferences.enabledLanguages.changes(),
            extensionManager.availableExtensionsFlow,
            // SY -->
            extensionManager.loadedExtensionsFlow,
            extensionManager.notLoadedExtensionsFlow,
            // SY <--
        ) { enabledLanguage, availableExtensions, loadedExtensions, notLoadedExtensions ->
            buildList {
                availableExtensions.forEach { ext ->
                    ext.sources.forEach { add(it.lang) }
                }
                // SY -->
                // Installed extensions count too, so the filter isn't empty
                // before any store listing has been fetched.
                loadedExtensions.forEach { ext ->
                    add(ext.lang)
                    ext.sources.forEach { add(it.lang) }
                }
                notLoadedExtensions.forEach { ext ->
                    ext.lang?.let(::add)
                }
                // SY <--
                // SY -->
                // Complete list: every language can be switched on even
                // when no enabled store offers it yet.
                addAll(LocaleHelper.allSourceLanguages())
                // SY <--
            }
                .distinct()
                .sortedWith(
                    compareBy<String> { it !in enabledLanguage }.then(LocaleHelper.comparator),
                )
        }
    }
}
