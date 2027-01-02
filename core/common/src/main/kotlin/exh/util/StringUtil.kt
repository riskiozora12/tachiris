package exh.util

import tachiyomi.core.common.util.system.RustWave1
import java.util.Locale

/**
 * SY-specific file
 */
fun Collection<String>.trimAll() = map { it.trim() }
fun Collection<String>.dropBlank() = filter { it.isNotBlank() }
fun Collection<String>.dropEmpty() = filter { it.isNotEmpty() }

fun String.trimOrNull() = RustWave1.trimOrNull(this)?.value ?: trim().nullIfBlank()

fun String.nullIfBlank(): String? = RustWave1.nullIfBlank(this)?.value ?: ifBlank { null }

fun String.capitalize(locale: Locale = Locale.getDefault()) =
    replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
