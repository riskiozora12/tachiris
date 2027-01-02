package tachiyomi.core.common.util.system

import rustanything.TachirisRsNative

/**
 * SY-specific file
 *
 * Wave-1 pure units in Rust (`rust/tachiris/src/wave1.rs`, verified with
 * rust-anything: 3949/3949 recorded cases, 2441/2441 fuzz, gate PASS).
 * Every function returns null when the bridge is unavailable or the call
 * fails, and the call site then runs its original Kotlin body. Nullable
 * results are wrapped in [Box] so a legitimate null is not confused with
 * a bridge failure.
 */
object RustWave1 {
    class Box<T>(val value: T)

    private fun call(op: Int, a: String = "", b: String = "", num: Long = 0, dbl: Double = 0.0): String? =
        RustNative.bridge { slot -> TachirisRsNative.n_wave1(op, a, b, num, dbl, slot) }

    private fun nullable(op: Int, a: String, dbl: Double = 0.0): Box<String?>? {
        val out = call(op, a, dbl = dbl) ?: return null
        return Box(if (out == "\u0000") null else out.removePrefix("\u0001"))
    }

    fun byteSize(s: String): Int? = call(0, s)?.toIntOrNull()

    fun takeBytes(s: String, n: Int): String? = call(1, s, num = n.toLong())

    fun nullIfBlank(s: String): Box<String?>? = nullable(2, s)

    fun trimOrNull(s: String): Box<String?>? = nullable(3, s)

    fun chapterToDouble(number: String): Double? =
        call(4, number)?.toLongOrNull()?.let { Double.fromBits(it) }

    fun chapterFromDouble(value: Double): Box<String?>? = nullable(5, "", dbl = value)

    fun legacyLangOf(language: String): String? = call(6, language)

    fun languageOf(lang: String): String? = call(7, lang)

    fun isHostInDomain(host: String, domain: String): Boolean? =
        call(8, host, domain)?.let { it == "1" }

    fun isSameSiteAs(host: String, otherHost: String): Boolean? =
        call(9, host, otherHost)?.let { it == "1" }

    fun mangaIdFromUrl(url: String): String? = call(10, url)

    fun chapterIdFromUrl(url: String): String? = call(11, url)

    fun hidToLong(s: String): Long? = call(12, s)?.toLongOrNull()

    fun longToHid(value: Long): String? = call(13, num = value)

    /** Triple of namespace (null when absent), name and tag type. */
    fun parseTag(tag: String): Triple<String?, String, Int>? {
        val out = call(14, tag) ?: return null
        val lenEnd = out.indexOf(':')
        if (lenEnd < 0) return null
        val nsLen = out.substring(0, lenEnd).toIntOrNull() ?: return null
        val nsStart = lenEnd + 1
        if (nsStart + nsLen >= out.length) return null
        val namespace = out.substring(nsStart, nsStart + nsLen).ifEmpty { null }
        val rest = out.substring(nsStart + nsLen + 1)
        val kindStart = rest.lastIndexOf(':')
        if (kindStart < 0) return null
        val kind = rest.substring(kindStart + 1).toIntOrNull() ?: return null
        return Triple(namespace, rest.substring(0, kindStart), kind)
    }

    fun wrapTag(namespace: String, tag: String): String? = call(15, namespace, tag)

    fun wrapTagHitomi(namespace: String, tag: String): String? = call(16, namespace, tag)

    fun wrapTagNHentai(namespace: String, tag: String): String? = call(17, namespace, tag)
}
