package tachiyomi.core.common.util.system

import rustanything.TachirisRsNative

/**
 * SY-specific file
 *
 * Wave-3 pure units in Rust (`rust/tachiris/src/wave3.rs`, verified with
 * rust-anything: 5004/5004 recorded cases, 3219/3219 fuzz, gate PASS).
 * Every function returns null when the bridge is unavailable or the call
 * fails, and the call site then runs its original Kotlin body. Nullable
 * results are wrapped in [Box].
 */
object RustWave3 {
    class Box<T>(val value: T)

    private fun call(op: Int, a: String = "", b: String = "", num: Long = 0): String? =
        RustNative.bridge { slot -> TachirisRsNative.n_wave3(op, a, b, num, 0.0, slot) }

    private fun nullable(op: Int, a: String): Box<String?>? {
        val out = call(op, a) ?: return null
        return Box(if (out == "\u0000") null else out.removePrefix("\u0001"))
    }

    private fun bool(op: Int, a: String, b: String = ""): Boolean? =
        call(op, a, b)?.let { it == "1" }

    fun unescapeSearchValue(value: String): String? = call(0, value)

    fun isWordAtSearch(input: String, i: Int, word: String): Boolean? =
        call(1, input, word, i.toLong())?.let { it == "1" }

    fun normalizeSearchQuery(input: String): String? = call(2, input)

    /** Encoded tokens, one per line, fields separated by \u0001. */
    fun tokenizeSearchEncoded(input: String): String? = call(3, input)

    fun isRequestHeaderSafe(name: String, value: String): Boolean? = bool(4, name, value)

    fun userAgentForChromeVersion(chromeVersion: Int?): String? =
        call(5, num = (chromeVersion ?: 0).toLong())

    fun sanitizedDefaultUserAgent(stored: String, engineChromeVersion: Int?): String? =
        call(6, stored, num = (engineChromeVersion ?: -1).toLong())

    fun isDesktopUserAgent(userAgent: String?): Boolean? = bool(7, userAgent ?: "")

    fun webViewUserAgent(sourceUserAgent: String?, defaultUserAgent: String): String? =
        call(8, sourceUserAgent ?: "", defaultUserAgent)

    /** Encoded "platform\u0001platformVersion\u0001model\u0001mobile(0/1)". */
    fun clientHintProfileEncoded(userAgent: String): String? = call(9, userAgent)

    /** Encoded brand triples, one per line: "brand\u0001major\u0001full". */
    fun chromeBrandVersionsEncoded(major: Int, fullVersion: String): String? =
        call(10, fullVersion, num = major.toLong())

    fun parseRetryAfterSeconds(value: String?): Box<Long?>? =
        nullable(11, value ?: "")?.let { Box(it.value?.toLongOrNull()) }

    fun isPrivateKey(key: String): Boolean? = bool(12, key)

    fun privateKeyOf(key: String): String? = call(13, key)

    fun isAppStateKey(key: String): Boolean? = bool(14, key)

    fun appStateKeyOf(key: String): String? = call(15, key)

    fun followStatusToDex(name: String): String? = call(16, name)

    fun followStatusFromDex(value: String?): String? = call(17, value ?: "")

    fun followStatusFromLong(value: Long): String? = call(18, num = value)

    fun isImageName(name: String): Boolean? = bool(19, name)

    fun extensionFromMimeType(mime: String): Box<String?>? = nullable(20, mime)

    fun imageExtensionOf(url: String): String? = call(21, url)

    fun encodeUrlForm(imageUrl: String): String? = call(22, imageUrl)

    /** Encoded list, one entry per line. */
    fun parseGalleriesEncoded(galleries: String, baseUrl: String): String? =
        call(23, galleries, baseUrl)

    fun booleanToLong(value: Boolean): Long? =
        call(24, num = if (value) 1 else 0)?.toLongOrNull()
}
