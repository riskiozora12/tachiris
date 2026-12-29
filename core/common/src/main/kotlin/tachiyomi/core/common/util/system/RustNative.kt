package tachiyomi.core.common.util.system

import rustanything.TachirisRsNative

/**
 * SY-specific file
 *
 * Availability gate for the Rust hot-path library (`rust/tachiris`,
 * `libtachiris_rs.so`): every call site falls back to its original Kotlin
 * implementation, so a missing or broken library costs performance, never a
 * crash. A linkage failure (library or class not loadable) disables the
 * bridge for the rest of the process; per-call failures like a corrupt JPEG
 * only send that one call to the fallback.
 */
object RustNative {
    // 0 = unknown, 1 = available, 2 = disabled
    @Volatile
    private var state = 0

    val available: Boolean
        get() = when (state) {
            1 -> true
            2 -> false
            else -> synchronized(this) {
                when (state) {
                    1 -> true
                    2 -> false
                    else -> {
                        state = if (runCatching { TachirisRsNative.ensureLoaded() }.isSuccess) 1 else 2
                        state == 1
                    }
                }
            }
        }

    private fun disableOnLinkageFailure(t: Throwable) {
        if (t is UnsatisfiedLinkError || t is NoClassDefFoundError) {
            state = 2
        }
    }

    /**
     * Runs one bridge call with its error slot: `null` means the call is not
     * usable (library missing or the call failed) and the caller runs its
     * Kotlin fallback. A failure the Rust side reports is thrown here and
     * caught, so the fallback runs instead.
     */
    fun <T : Any> bridge(f: (Array<String>) -> T?): T? {
        if (!available) return null
        return try {
            val slot = TachirisRsNative.slot()
            val out = f(slot)
            if (out == null) {
                TachirisRsNative.check(slot)
                null
            } else {
                out
            }
        } catch (t: Throwable) {
            // RC18-05: OOM/stack overflow must not fall back to a bigger
            // Kotlin decode in an already exhausted heap.
            if (t is OutOfMemoryError || t is StackOverflowError) throw t
            disableOnLinkageFailure(t)
            null
        }
    }

    /** The bridge version, or null when the library is not linked. */
    fun version(): String? = bridge { TachirisRsNative.n_version() }
}
