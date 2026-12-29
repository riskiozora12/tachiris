package mihon.domain.extension.model

data class ExtensionStore(
    val indexUrl: String,
    val name: String,
    val badgeLabel: String,
    val signingKey: String,
    val contact: Contact,
    val isLegacy: Boolean,
    val extensionListUrl: String?,
    val iconUrl: String?,
) {
    data class Contact(
        val website: String,
        val discord: String?,
    )

    // SY -->

    /**
     * Why a refreshed copy of this store must not replace it, or null when
     * it may. The signing key is what makes extensions from this store
     * trusted, so a refresh that quietly swaps it (or moves the index to
     * another URL) would hand that trust to whoever now answers there.
     * The user re-adding the store is the confirmation path. A store
     * migrated from preferences has no key yet; its first fetch fills it.
     */
    fun refreshRejection(refreshed: ExtensionStore): String? = when {
        signingKey != NO_SIGNING_KEY && refreshed.signingKey != signingKey ->
            "signing key changed"
        refreshed.indexUrl != indexUrl ->
            "index URL changed"
        else -> null
    }

    companion object {
        const val NO_SIGNING_KEY = "NO_SIGNING_KEY"
    }
    // SY <--
}
