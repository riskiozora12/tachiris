package tachiyomi.domain.source.model

import eu.kanade.tachiyomi.source.Source
import tachiyomi.core.common.util.system.RustWave1

/**
 * The source's language in the form the app filters and groups by: [Source.lang], or for a source that only gives
 * [Source.language], that with `"mul"` and `"und"` as `"all"` and `"other"`.
 */
@Suppress("DEPRECATION")
val Source.legacyLang: String
    get() = lang.ifEmpty { legacyLangOf(language) }

fun legacyLangOf(language: String): String = RustWave1.legacyLangOf(language) ?: when (language) {
    "mul" -> "all"
    "und" -> "other"
    else -> language
}

fun languageOf(lang: String): String = RustWave1.languageOf(lang) ?: when (lang) {
    "all" -> "mul"
    "other" -> "und"
    else -> lang
}
