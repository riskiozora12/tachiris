package tachiyomi.core.common.util.system

import rustanything.TachirisRsNative

/**
 * SY-specific file
 *
 * Wave-5 pure units in Rust (`rust/tachiris/src/wave5.rs`, verified with
 * rust-anything against the original Kotlin bodies). Every function returns
 * null when the bridge is unavailable or the call fails, and the call site
 * then runs its original Kotlin body, so original exceptions surface
 * unchanged. Nullable results are wrapped in [Box].
 */
object RustWave5 {
    class Box<T>(val value: T)

    private fun call(
        op: Int,
        a: String = "",
        b: String = "",
        num: Long = 0,
        dbl: Double = 0.0,
    ): String? =
        RustNative.bridge { slot -> TachirisRsNative.n_wave5(op, a, b, num, dbl, slot) }

    private fun nullable(op: Int, a: String = "", num: Long = 0, dbl: Double = 0.0): Box<String?>? {
        val out = call(op, a, num = num, dbl = dbl) ?: return null
        return Box(if (out == "\u0000") null else out.removePrefix("\u0001"))
    }

    fun anilistIndexToScore(pref: String, index: Int): Double? =
        call(0, pref, num = index.toLong())?.toDoubleOrNull()

    fun anilistDisplayScoreSpecial(pref: String, score: Double): Box<String?>? =
        nullable(1, pref, dbl = score)

    fun kitsuIndexToScore(system: String, index: Int): Double? =
        call(2, system, num = index.toLong())?.toDoubleOrNull()

    fun kitsuDisplayScore(system: String, score: Double): String? =
        call(3, system, dbl = score)

    fun mangabakaIndexToScore(pref: String, index: Int): Double? =
        call(4, pref, num = index.toLong())?.toDoubleOrNull()

    fun mangaUpdatesIndexToScore(index: Int): Double? =
        call(5, num = index.toLong())?.toDoubleOrNull()

    fun mangaUpdatesDisplayScore(score: Double): String? = call(6, dbl = score)

    fun scoreIntDisplay(score: Double): String? = call(7, dbl = score)

    fun hasSensitiveUrlParts(imageUrl: String): Boolean? =
        call(8, imageUrl)?.let { it == "1" }

    fun normalizeDataSaverServer(raw: String): String? = call(9, raw)

    fun triStateApply(filter: String, predicate: Boolean): Boolean? =
        call(10, filter, num = if (predicate) 1 else 0)?.let { it == "1" }

    fun defaultReaderTypeFlag(type: String): Box<Int?>? =
        nullable(11, type)?.let { Box(it.value?.toIntOrNull()) }

    fun toChapterNumber(text: String?): Double? =
        call(12, text ?: "")?.toDoubleOrNull()

    fun toScanlatorJoined(joined: String): Box<String?>? = nullable(13, joined)

    fun contentAccessCode(name: String): Int? = call(14, name)?.toIntOrNull()

    fun contentAccessOf(code: Int, hasUnlockAt: Boolean): String? =
        call(15, num = code.toLong(), dbl = if (hasUnlockAt) 1.0 else 0.0)

    fun librarySortTypeFlag(flag: Long): Long? = call(16, num = flag)?.toLongOrNull()

    fun librarySortDirectionFlag(flag: Long): Long? = call(17, num = flag)?.toLongOrNull()

    fun mangaTrackerNameFromKey(key: String): Box<String?>? = nullable(18, key)

    fun chapterDedupKeepIds(encoded: String, currentId: Long): String? =
        call(19, encoded, num = currentId)

    fun nextUnreadIndex(readFlags: String, sortDescending: Boolean, ehBased: Boolean): Int? =
        call(
            20,
            readFlags,
            num = ((if (sortDescending) 2 else 0) + (if (ehBased) 1 else 0)).toLong(),
        )?.toIntOrNull()
}
