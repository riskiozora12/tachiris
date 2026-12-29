package eu.kanade.tachiyomi.extension

import java.net.URI

/**
 * SY-specific file
 * Identity of the built-in extension stores.
 *
 * A store only counts as a built-in when its index URL is on GitHub and its
 * path starts with that store's exact owner/repo. Matching a bare substring
 * let any foreign host carrying the marker in its path stand in for the
 * built-in, so the genuine store was never seeded and the foreign one was
 * switched on in its place.
 */
internal object BuiltInStoreMatcher {

    /** The default extension store since 2.0.0. */
    const val OWN_STORE_INDEX_URL =
        "https://raw.githubusercontent.com/riskiozora12/tachirust-extensions/repo/index.json"

    const val KEIYOUSHI_STORE_INDEX_URL =
        "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb"

    const val KOMIKKU_STORE_INDEX_URL =
        "https://raw.githubusercontent.com/komikku-app/extensions/repo/index.pb"

    /** Built-in stores as index URL to enabled-by-default. Verified live 22 Dec 2026. */
    val BUILT_IN_STORES = listOf(
        KEIYOUSHI_STORE_INDEX_URL to false,
        KOMIKKU_STORE_INDEX_URL to false,
        OWN_STORE_INDEX_URL to true,
    )

    /** GitHub owner/repo pairs that are the same store under another address. */
    private val REPOSITORIES = mapOf(
        KEIYOUSHI_STORE_INDEX_URL to listOf("keiyoushi" to "extensions"),
        KOMIKKU_STORE_INDEX_URL to listOf(
            "komikku-app" to "extensions",
            "yuzono" to "manga-repo",
            "cuong-tran" to "manga-repo",
        ),
        OWN_STORE_INDEX_URL to listOf("riskiozora12" to "tachirust-extensions"),
    )

    private val GITHUB_HOSTS = setOf("raw.githubusercontent.com", "github.com")

    fun isSameBuiltInStore(canonicalIndexUrl: String, candidateIndexUrl: String): Boolean {
        if (candidateIndexUrl == canonicalIndexUrl) return true
        val repositories = REPOSITORIES[canonicalIndexUrl] ?: return false
        val uri = try {
            URI(candidateIndexUrl)
        } catch (e: Exception) {
            return false
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.host?.lowercase() !in GITHUB_HOSTS) return false
        if (uri.userInfo != null) return false
        if (uri.port != -1 && uri.port != 443) return false
        // Raw path: an encoded or dot segment is not the plain owner/repo
        // path, whatever a server might later decode it to.
        val segments = uri.rawPath?.removePrefix("/")?.split("/") ?: return false
        if (segments.size < 3) return false
        if (segments.any { it.isEmpty() || it == "." || it == ".." || '%' in it || '\\' in it }) return false
        return repositories.any { (owner, repo) ->
            segments[0].equals(owner, ignoreCase = true) && segments[1].equals(repo, ignoreCase = true)
        }
    }

    /** The existing addresses that are this built-in store. */
    fun matchingUrls(canonicalIndexUrl: String, existingUrls: Collection<String>): Set<String> {
        return existingUrls.filter { isSameBuiltInStore(canonicalIndexUrl, it) }.toSet()
    }

    /**
     * Addresses to switch off before inserting a seeded-off store, so the
     * store is never on if the process dies between the DB insert and the
     * preference write that used to follow it.
     */
    fun urlsToDisableBeforeInsert(canonicalIndexUrl: String, existingUrls: Collection<String>): Set<String> {
        return matchingUrls(canonicalIndexUrl, existingUrls) + canonicalIndexUrl
    }

    /**
     * Addresses to force off while seeding has not finished. Covers the
     * death-after-insert window: the store is already in the DB under its
     * (possibly redirected) address, but the seeded flag was never set.
     * Once seeding finished, the user's own toggle is left alone.
     */
    fun urlsToEnforceDisabled(
        canonicalIndexUrl: String,
        existingUrls: Collection<String>,
        seedingPending: Boolean,
    ): Set<String> {
        if (!seedingPending) return emptySet()
        return urlsToDisableBeforeInsert(canonicalIndexUrl, existingUrls)
    }
}
