package eu.kanade.tachiyomi.ui.browse.extension.details

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.extension.interactor.ExtensionSourceItem
import eu.kanade.domain.extension.interactor.GetExtensionSources
import eu.kanade.domain.source.interactor.ToggleIncognito
import eu.kanade.domain.source.interactor.ToggleSource
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.system.LocaleHelper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import logcat.LogPriority
import okhttp3.HttpUrl.Companion.toHttpUrl
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.legacyLang
import kotlin.time.Duration.Companion.seconds

@AssistedInject
class ExtensionDetailsViewModel(
    @Assisted pkgName: String,
    private val context: Context,
    private val network: NetworkHelper,
    private val extensionManager: ExtensionManager,
    private val getExtensionSources: GetExtensionSources,
    private val toggleSource: ToggleSource,
    private val toggleIncognito: ToggleIncognito,
    private val preferences: SourcePreferences,
) : ViewModel() {

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(pkgName: String): ExtensionDetailsViewModel
    }

    val state: StateFlow<State> = extensionManager.loadedExtensionsFlow
        .map { it.firstOrNull { extension -> extension.pkgName == pkgName } }
        .distinctUntilChanged()
        .flatMapLatest { extension ->
            if (extension == null) return@flatMapLatest flowOf(State.Uninstalled)
            combine(
                subscribeToSources(extension),
                preferences.incognitoExtensions.changes().map { pkgName in it }.distinctUntilChanged(),
                // P19-606: per-source messages from the store listing.
                extensionManager.availableExtensionsFlow.map { listings ->
                    listings.firstOrNull { it.pkgName == pkgName }
                        ?.sources
                        ?.mapNotNull { it.message?.takeIf { msg -> msg.isNotBlank() } }
                        .orEmpty()
                }.distinctUntilChanged(),
            ) { sources, isIncognito, sourceMessages ->
                State.Success(
                    extension = extension,
                    isIncognito = isIncognito,
                    sources = sources,
                    sourceMessages = sourceMessages,
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), State.Loading)

    private val successState: State.Success?
        get() = state.value as? State.Success

    private fun subscribeToSources(extension: Extension.Loaded): Flow<List<ExtensionSourceItem>> {
        return getExtensionSources.subscribe(extension)
            .map {
                it.sortedWith(
                    compareBy(
                        { !it.enabled },
                        { item ->
                            item.source.name.takeIf { item.labelAsName }
                                ?: LocaleHelper.getSourceDisplayName(item.source.legacyLang, context).lowercase()
                        },
                    ),
                )
            }
            .catch { throwable ->
                logcat(LogPriority.ERROR, throwable)
                emit(listOf())
            }
    }

    fun clearCookies() {
        val extension = successState?.extension ?: return

        // P19-606: also clear cookies for store-listed mirror URLs.
        val mirrorUrls = extensionManager.availableExtensionsFlow.value
            .firstOrNull { it.pkgName == extension.pkgName }
            ?.sources
            ?.flatMap { it.mirrorUrls }
            .orEmpty()
        val urls = (
            extension.sources
                .filterIsInstance<HttpSource>()
                // P19-604: a throwing getHomeUrl/baseUrl skips that source only.
                .flatMap {
                    listOfNotNull(
                        runCatching { it.baseUrl }.getOrNull(),
                        runCatching { it.getHomeUrl() }.getOrNull(),
                    )
                }
                .filter { it.isNotEmpty() } + mirrorUrls
            )
            .filter { it.isNotEmpty() }
            .flatMap { url ->
                // Session cookies often live on auth/api subdomains.
                val parsed = runCatching { url.toHttpUrl() }.getOrNull()
                if (parsed == null) {
                    listOf(url)
                } else {
                    val host = parsed.host.removePrefix("www.")
                    listOf(url) + listOf("www", "api", "auth", "login", "accounts", "m")
                        .map { "https://$it.$host/" } + "https://$host/"
                }
            }
            .distinct()

        val cleared = urls.sumOf {
            try {
                network.cookieJar.remove(it.toHttpUrl())
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to clear cookies for $it" }
                0
            }
        }

        logcat { "Cleared $cleared cookies for: ${urls.joinToString()}" }
    }

    fun uninstallExtension() {
        val extension = successState?.extension ?: return
        // Don't leave the session behind for a future reinstall.
        clearCookies()
        extensionManager.uninstallExtension(extension)
    }

    fun toggleSource(sourceId: Long) {
        toggleSource.await(sourceId)
    }

    fun toggleSources(enable: Boolean) {
        successState?.extension?.sources
            ?.map { it.id }
            ?.let { toggleSource.await(it, enable) }
    }

    fun toggleIncognito(enable: Boolean) {
        successState?.extension?.pkgName?.let { packageName ->
            toggleIncognito.await(packageName, enable)
        }
    }

    sealed interface State {

        data object Loading : State

        data object Uninstalled : State

        @Immutable
        data class Success(
            val extension: Extension.Loaded,
            val isIncognito: Boolean,
            val sources: List<ExtensionSourceItem>,
            val sourceMessages: List<String> = emptyList(),
        ) : State
    }
}
