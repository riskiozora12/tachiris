package eu.kanade.tachiyomi.extension.util

import mihon.domain.extension.model.ContentWarning

/**
 * SY-specific file
 *
 * Checks a downloaded extension APK against the store listing it was
 * downloaded for. The store's signing key alone is not enough: an index
 * entry can name one package, version and content warning while its APK
 * URL serves another package signed with the same key, which would slip
 * past the content-warning filter and never match the update check.
 */
internal object ExtensionApkValidator {

    /** Why the APK must not be installed, or null when it matches. */
    fun rejection(
        listingPkgName: String,
        listingVersionCode: Long,
        listingContentWarning: ContentWarning,
        storeSigningKey: String,
        apkPkgName: String?,
        apkVersionCode: Long,
        apkContentWarning: ContentWarning?,
        apkSignatures: List<String>,
    ): String? = when {
        storeSigningKey !in apkSignatures ->
            "isn't signed with the store's key"
        apkPkgName != listingPkgName ->
            "is package $apkPkgName, not the listed $listingPkgName"
        apkVersionCode != listingVersionCode ->
            "is version code $apkVersionCode, not the listed $listingVersionCode"
        apkContentWarning == null ->
            "declares no content warning in its manifest"
        apkContentWarning != listingContentWarning ->
            "declares $apkContentWarning in its manifest, not the listed $listingContentWarning"
        else -> null
    }
}
