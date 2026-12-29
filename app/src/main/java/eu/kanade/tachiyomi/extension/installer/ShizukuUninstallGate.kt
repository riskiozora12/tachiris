package eu.kanade.tachiyomi.extension.installer

import eu.kanade.tachiyomi.extension.model.Extension

/**
 * SY-specific file
 *
 * Which extensions may be uninstalled silently through Shizuku: only our
 * own store's system-installed extensions, signed with that store's key.
 * Everything else keeps the normal Android dialog (or instant private
 * delete), so the privileged shell is never pointed at a package we did
 * not ship.
 *
 * The expected signing key is pinned here, not read from the store row:
 * that row can be rewritten by a store refresh, a restored backup or a
 * sync payload (S-01), and a gate that trusts it would silently uninstall
 * any package signed with an attacker's key. Rotating the extension
 * signing key means updating this pin in the same release.
 */
object ShizukuUninstallGate {

    /** SHA-256 of the tachirust-extensions signing certificate, as published in its index. */
    const val OWN_STORE_SIGNING_KEY =
        "97b97c484bd78bbfa2ee5fe5a649f1989c86201d5aa7a1c3ca3465161131de37"

    fun isEligible(
        extension: Extension.Installed,
        ownStoreIndexUrl: String,
        ownStoreSigningKey: String = OWN_STORE_SIGNING_KEY,
    ): Boolean {
        val store = extension.store ?: return false
        return extension.isShared &&
            store.indexUrl == ownStoreIndexUrl &&
            store.signingKey.equals(ownStoreSigningKey, ignoreCase = true) &&
            extension.signatures.any { it.equals(ownStoreSigningKey, ignoreCase = true) }
    }
}
