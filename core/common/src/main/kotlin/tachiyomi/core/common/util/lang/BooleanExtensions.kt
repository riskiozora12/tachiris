package tachiyomi.core.common.util.lang

import tachiyomi.core.common.util.system.RustWave3

fun Boolean.toLong() = RustWave3.booleanToLong(this) ?: if (this) 1L else 0L
