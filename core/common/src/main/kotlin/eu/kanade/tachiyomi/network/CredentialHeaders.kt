package eu.kanade.tachiyomi.network

import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tachiyomi.core.common.util.system.RustWave1

/**
 * SY-specific file
 *
 * Session cookies and bearer tokens belong to the site that issued them. Image and CDN hosts are
 * routinely third parties, so credential headers must not follow a request just because it was
 * built with a source's headers or sent through a source's client.
 */

private fun String.normalizedHost(): String = trim().lowercase().removeSuffix(".")

/** True when this host is [domain] or a subdomain of it, never for a look-alike suffix. */
fun String.isHostInDomain(domain: String): Boolean {
    // SY -->
    RustWave1.isHostInDomain(this, domain)?.let { return it }
    // SY <--
    val host = normalizedHost()
    val parent = domain.normalizedHost()
    return host.isNotEmpty() && parent.isNotEmpty() && (host == parent || host.endsWith(".$parent"))
}

fun String.isHostInDomains(domains: Collection<String>): Boolean = domains.any { isHostInDomain(it) }

/**
 * True when the two hosts are the same site for credential purposes: equal, or one a subdomain of
 * the other (a source on `www.example.com` serving covers from `cdn.example.com`, or the reverse).
 */
fun String.isSameSiteAs(otherHost: String): Boolean =
    // SY -->
    RustWave1.isSameSiteAs(this, otherHost)
        ?: (isHostInDomain(otherHost) || otherHost.isHostInDomain(this))
// SY <--

/**
 * These headers with `Cookie` and `Authorization` removed unless [url]'s host is allowed.
 * Everything else (Referer, User-Agent, ...) is kept, since image hosts often require it.
 */
fun Headers.withoutCredentials(): Headers = newBuilder()
    .removeAll("Cookie")
    .removeAll("Authorization")
    .build()

fun Headers.withoutCredentialsUnless(url: HttpUrl, isAllowedHost: (String) -> Boolean): Headers {
    return if (isAllowedHost(url.host)) this else withoutCredentials()
}

/** [withoutCredentialsUnless] for a source's headers sent to an image on [url]. */
fun Headers.withoutCredentialsUnlessSameSite(url: HttpUrl, baseUrl: String?): Headers {
    val baseHost = baseUrl?.toHttpUrlOrNull()?.host ?: return withoutCredentialsUnless(url) { false }
    return withoutCredentialsUnless(url) { it.isSameSiteAs(baseHost) }
}
