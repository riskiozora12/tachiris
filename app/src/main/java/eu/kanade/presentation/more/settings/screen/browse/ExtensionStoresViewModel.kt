package eu.kanade.presentation.more.settings.screen.browse

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionAutoUpdateWorker
import eu.kanade.tachiyomi.extension.ExtensionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.domain.extension.interactor.AddExtensionStore
import mihon.domain.extension.interactor.GetExtensionStores
import mihon.domain.extension.interactor.RemoveExtensionStore
import mihon.domain.extension.interactor.UpdateExtensionStores
import mihon.domain.extension.model.ExtensionStore
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class ExtensionStoresViewModel(
    private val getExtensionStores: GetExtensionStores,
    private val addExtensionStore: AddExtensionStore,
    private val removeExtensionStore: RemoveExtensionStore,
    private val updateExtensionStores: UpdateExtensionStores,
    private val extensionManager: ExtensionManager,
    // SY -->
    private val preferences: SourcePreferences,
    private val context: Context,
    // SY <--
) : ViewModel() {

    private val dialog = MutableStateFlow<ExtensionStoreDialog?>(null)

    val state: StateFlow<ExtensionStoreScreenState> = combine(
        getExtensionStores.subscribe(),
        dialog,
        // SY -->
        preferences.disabledExtensionStores.changes(),
        preferences.autoUpdateExtensions.changes(),
        // SY <--
    ) { stores, dialog, disabledStores, autoUpdate ->
        ExtensionStoreScreenState.Success(
            stores = stores,
            dialog = dialog,
            // SY -->
            disabledStores = disabledStores,
            autoUpdateExtensions = autoUpdate,
            // SY <--
        )
    }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), ExtensionStoreScreenState.Loading)

    /**
     * Creates and adds a new repo to the database.
     *
     * @param baseUrl The baseUrl of the repo to create.
     */
    fun createRepo(baseUrl: String) {
        viewModelScope.launch {
            dialog.update {
                when (it) {
                    is ExtensionStoreDialog.Create -> it.copy(processing = true)
                    is ExtensionStoreDialog.Confirm -> it.copy(processing = true)
                    else -> it
                }
            }
            addExtensionStore(baseUrl)
                .onSuccess {
                    extensionManager.findAvailableExtensions(force = true)
                    dismissDialog()
                }
                .onFailure { throwable ->
                    dialog.update {
                        when (it) {
                            is ExtensionStoreDialog.Create -> it.copy(
                                processing = false,
                                errorMessage = throwable.message ?: "unknown error",
                            )
                            is ExtensionStoreDialog.Confirm -> it.copy(
                                processing = false,
                                errorMessage = throwable.message ?: "unknown error",
                            )
                            else -> it
                        }
                    }
                }
        }
    }

    /**
     * Refreshes information for each repository.
     */
    fun refreshRepos() {
        viewModelScope.launch(Dispatchers.IO) {
            updateExtensionStores(preferences.disabledExtensionStores.get())
        }
    }

    /**
     * Deletes the given repo from the database
     */
    fun deleteRepo(baseUrl: String) {
        viewModelScope.launch(Dispatchers.IO) {
            removeExtensionStore(baseUrl)
            extensionManager.findAvailableExtensions(force = true)
        }
    }

    // SY -->
    fun setStoreEnabled(store: ExtensionStore, enabled: Boolean) {
        val disabled = preferences.disabledExtensionStores.get()
        preferences.disabledExtensionStores.set(
            if (enabled) disabled - store.indexUrl else disabled + store.indexUrl,
        )
        viewModelScope.launch(Dispatchers.IO) {
            extensionManager.findAvailableExtensions(force = true)
        }
    }

    fun setAutoUpdateExtensions(enabled: Boolean) {
        preferences.autoUpdateExtensions.set(enabled)
        ExtensionAutoUpdateWorker.setupTask(context)
    }
    // SY <--

    fun addFromDeeplink(storeIndexUrl: String) {
        viewModelScope.launch(Dispatchers.IO) {
            // P19-303: show/fetch only the normalized URL, and reject
            // userinfo/control/bidi tricks that disguise the real host.
            val normalized = normalizeStoreDeeplinkUrl(storeIndexUrl)
            if (normalized == null) {
                dialog.update {
                    ExtensionStoreDialog.Confirm(
                        url = storeIndexUrl,
                        alreadyExists = false,
                        errorMessage = "Invalid or unsafe store URL",
                    )
                }
                return@launch
            }
            val alreadyExists = getExtensionStores.get().any { it.indexUrl == normalized }
            dialog.update { ExtensionStoreDialog.Confirm(url = normalized, alreadyExists = alreadyExists) }
        }
    }

    fun showDialog(dialog: ExtensionStoreDialog) {
        this.dialog.update { dialog }
    }

    fun dismissDialog() {
        dialog.update { null }
    }
}

sealed class ExtensionStoreDialog {
    data class Create(val processing: Boolean = false, val errorMessage: String? = null) : ExtensionStoreDialog()
    data class Delete(val store: ExtensionStore) : ExtensionStoreDialog()
    data class Confirm(
        val url: String,
        val alreadyExists: Boolean = false,
        val processing: Boolean = false,
        val errorMessage: String? = null,
    ) : ExtensionStoreDialog()
}

sealed class ExtensionStoreScreenState {

    @Immutable
    data object Loading : ExtensionStoreScreenState()

    @Immutable
    data class Success(
        val stores: List<ExtensionStore>,
        val dialog: ExtensionStoreDialog? = null,
        // SY -->
        val disabledStores: Set<String> = emptySet(),
        val autoUpdateExtensions: Boolean = true,
        // SY <--
    ) : ExtensionStoreScreenState() {

        val isEmpty: Boolean
            get() = stores.isEmpty()
    }
}


/**
 * P19-303: returns the canonical form of a deeplink store URL, or null when
 * it carries userinfo, control/bidi characters, or is not http(s). The
 * dialog displays this exact string, so what the user confirms is what
 * will be fetched.
 */
internal fun normalizeStoreDeeplinkUrl(raw: String): String? {
    if (raw.any { it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }) {
        return null
    }
    val url = raw.trim().toHttpUrlOrNull() ?: return null
    if (url.scheme != "https" && url.scheme != "http") return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (url.host.isEmpty()) return null
    return url.toString()
}
