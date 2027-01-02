package exh.util

import tachiyomi.core.common.util.system.RustWave4
import kotlin.math.floor

/**
 * SY-specific file
 */
fun Float.floor(): Int =
    // SY -->
    RustWave4.floorToInt(toDouble()) ?: floor(this).toInt()
// SY <--

fun Double.floor(): Int =
    // SY -->
    RustWave4.floorToInt(this) ?: floor(this).toInt()
// SY <--

fun Int.nullIfZero() = takeUnless { it == 0 }

fun Long.nullIfZero(): Long? =
    // SY -->
    RustWave4.nullIfZeroLong(this)?.value ?: takeUnless { it == 0L }
// SY <--
