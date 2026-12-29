package eu.kanade.tachiyomi.network

import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

class AndroidCookieJar : CookieJar {

    private val manager by lazy { CookieManager.getInstance() }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val urlString = url.toString()

        cookies.forEach { manager.setCookie(urlString, it.toString()) }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        return get(url)
    }

    /**
     * Cookies WebView would send to [url]. CookieManager exposes only
     * name=value pairs, so attributes are unknown: the returned cookies are
     * host-only for [url]'s host, path "/", session cookies, not httpOnly,
     * and secure only when [url] is https. Callers (extensions included)
     * must not treat those attributes as the server-set ones (F3).
     */
    fun get(url: HttpUrl): List<Cookie> {
        val cookies = manager.getCookie(url.toString())
        if (cookies.isNullOrEmpty()) return emptyList()
        return cookies.split(";").mapNotNull { part ->
            val pair = part.trim()
            val name = pair.substringBefore("=", "").trim()
            if (name.isEmpty() || "=" !in pair) return@mapNotNull null
            try {
                Cookie.Builder()
                    .name(name)
                    .value(pair.substringAfter("=").trim())
                    .hostOnlyDomain(url.host)
                    .path("/")
                    .apply { if (url.isHttps) secure() }
                    .build()
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }

    fun remove(url: HttpUrl, cookieNames: List<String>? = null, maxAge: Int = -1): Int {
        val urlString = url.toString()
        val cookies = manager.getCookie(urlString) ?: return 0

        fun List<String>.filterNames(): List<String> {
            return if (cookieNames != null) {
                this.filter { it in cookieNames }
            } else {
                this
            }
        }

        return cookies.split(";")
            .map { it.substringBefore("=") }
            .filterNames()
            .onEach { manager.setCookie(urlString, "$it=;Max-Age=$maxAge") }
            .count()
    }

    fun removeAll() {
        manager.removeAllCookies {}
    }
}
