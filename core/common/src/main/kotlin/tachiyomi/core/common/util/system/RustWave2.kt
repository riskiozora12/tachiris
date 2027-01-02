package tachiyomi.core.common.util.system

import rustanything.TachirisRsNative

/**
 * SY-specific file
 *
 * Wave-2 pure units in Rust (`rust/tachiris/src/wave2.rs`, verified with
 * rust-anything: 4105/4105 recorded cases, 2534/2534 fuzz, gate PASS;
 * Hash proven against standard vectors, rust-anything keeps
 * MessageDigest in Kotlin). Every function returns null when the bridge
 * is unavailable or the call fails, and the call site then runs its
 * original Kotlin body. Nullable results are wrapped in [Box].
 */
object RustWave2 {
    class Box<T>(val value: T)

    private fun call(op: Int, a: String = "", b: String = "", num: Long = 0, dbl: Double = 0.0): String? =
        RustNative.bridge { slot -> TachirisRsNative.n_wave2(op, a, b, num, dbl, slot) }

    private fun nullable(op: Int, a: String): Box<String?>? {
        val out = call(op, a) ?: return null
        return Box(if (out == "\u0000") null else out.removePrefix("\u0001"))
    }

    private fun bool(op: Int, a: String): Boolean? = call(op, a)?.let { it == "1" }

    fun formatNumber(value: Double): String? = call(0, dbl = value)

    fun parsePart(part: String): Int? = call(1, part)?.toIntOrNull()

    /** Encoded RecognizedNumber "<valueBits>:<letter>", Box(null) = none. */
    fun parseChapterName(name: String): Box<String?>? = nullable(2, name)

    /** Volume as f64 bits, Box(null) = none. */
    fun volumeFromName(name: String): Box<Double?>? =
        nullable(3, name)?.let { box -> Box(box.value?.toLongOrNull()?.let { Double.fromBits(it) }) }

    fun isBonusName(name: String): Boolean? = bool(4, name)

    fun isPrologueName(name: String): Boolean? = bool(5, name)

    fun cleanChapterName(mangaTitle: String, chapterName: String): String? = call(6, mangaTitle, chapterName)

    fun truncateToLength(s: String, maxBytes: Int): String? = call(7, s, num = maxBytes.toLong())

    fun buildValidFilenameLegacyHex(origName: String, maxBytes: Int): String? =
        call(8, origName, num = maxBytes.toLong())

    fun mdLangFromIso(isoCode: String): Box<String?>? = nullable(9, isoCode)

    fun mdLangFromExt(extLang: String): Box<String?>? = nullable(10, extLang)

    fun isNonHentaiTag(tag: String): Boolean? = bool(11, tag)

    fun isHentaiTag(tag: String): Boolean? = bool(12, tag)

    fun isHentaiSource(source: String): Boolean? = bool(13, source)

    fun isMangaTag(tag: String): Boolean? = bool(14, tag)

    fun isManhuaTag(tag: String): Boolean? = bool(15, tag)

    fun isManhwaTag(tag: String): Boolean? = bool(16, tag)

    fun isComicTag(tag: String): Boolean? = bool(17, tag)

    fun isWebtoonTag(tag: String): Boolean? = bool(18, tag)

    fun formatChapterNumberDisplay(chapterNumber: Double): String? = call(19, dbl = chapterNumber)

    fun mangaStatusFromCode(code: Int): String? = call(20, num = code.toLong())

    fun contentRatingFromCode(code: Int): Box<String?>? =
        call(21, num = code.toLong())?.let { Box(if (it == "\u0000") null else it.removePrefix("\u0001")) }

    fun preferredReadingModeFromCode(code: Int): Box<String?>? =
        call(22, num = code.toLong())?.let { Box(if (it == "\u0000") null else it.removePrefix("\u0001")) }

    fun sha256Hex(s: String): String? = call(23, s)

    fun md5Hex(s: String): String? = call(24, s)

    fun hashKeyForDisk(key: String): String? = call(25, key)
}
