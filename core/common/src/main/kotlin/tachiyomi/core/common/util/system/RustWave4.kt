package tachiyomi.core.common.util.system

import rustanything.TachirisRsNative

/**
 * SY-specific file
 *
 * Wave-4 pure units in Rust (`rust/tachiris/src/wave4.rs`, verified with
 * rust-anything against the original Kotlin bodies). Every function returns
 * null when the bridge is unavailable or the call fails, and the call site
 * then runs its original Kotlin body, so original exceptions surface
 * unchanged. Nullable results are wrapped in [Box].
 */
object RustWave4 {
    class Box<T>(val value: T)

    private fun call(
        op: Int,
        a: String = "",
        b: String = "",
        num: Long = 0,
        dbl: Double = 0.0,
    ): String? =
        RustNative.bridge { slot -> TachirisRsNative.n_wave4(op, a, b, num, dbl, slot) }

    private fun nullable(op: Int, a: String = "", num: Long = 0): Box<String?>? {
        val out = call(op, a, num = num) ?: return null
        return Box(if (out == "\u0000") null else out.removePrefix("\u0001"))
    }

    fun bangumiToApiStatus(status: Long): Int? = call(0, num = status)?.toIntOrNull()

    fun bangumiFromApiStatus(type: Int): Long? = call(1, num = type.toLong())?.toLongOrNull()

    fun mangabakaToApiStatus(status: Long): String? = call(2, num = status)

    fun mangabakaFromApiStatus(state: String): Long? = call(3, state)?.toLongOrNull()

    fun mangabakaDefaultStatus(pref: String): Long? = call(4, pref)?.toLongOrNull()

    fun mangabakaStoreDefaultStatus(defaultStatus: String): String? = call(5, defaultStatus)

    fun malToApiStatus(status: Long): Box<String?>? = nullable(6, num = status)

    fun malFromApiStatus(status: String?): Long? = call(7, status ?: "")?.toLongOrNull()

    fun hikkaToApiStatus(status: Long): String? = call(8, num = status)

    fun hikkaFromApiStatus(status: String): Long? = call(9, status)?.toLongOrNull()

    fun kitsuToApiStatus(status: Long): String? = call(10, num = status)

    fun kitsuFromApiStatus(status: String): Long? = call(11, status)?.toLongOrNull()

    fun shikimoriToApiStatus(status: Long): String? = call(12, num = status)

    fun shikimoriFromApiStatus(status: String): Long? = call(13, status)?.toLongOrNull()

    fun anilistToApiStatus(status: Long): String? = call(14, num = status)

    fun anilistFromApiStatus(status: String): Long? = call(15, status)?.toLongOrNull()

    fun anilistApiScore(scoreType: String, score: Double): String? =
        call(16, scoreType, dbl = score)

    fun mdParseStatus(status: String?): Int? = call(17, status ?: "")?.toIntOrNull()

    fun syncEventMessage(message: String): String? = call(18, message)

    fun libraryStatusGroupOrder(statusName: String): Long? =
        call(19, statusName)?.toLongOrNull()

    fun encryptionStrength(typeName: String): Int? = call(20, typeName)?.toIntOrNull()

    fun isEncryptionDowngrade(currentName: String, newName: String): Boolean? =
        call(21, currentName, newName)?.let { it == "1" }

    fun floorToInt(value: Double): Int? = call(22, dbl = value)?.toIntOrNull()

    fun nullIfZeroLong(value: Long): Box<Long?>? =
        nullable(23, num = value)?.let { Box(it.value?.toLongOrNull()) }
}
