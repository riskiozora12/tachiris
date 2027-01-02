package tachiyomi.domain.manga.model

import tachiyomi.core.common.util.system.RustWave2

/** The reading mode a source suggests for an entry, apart from the reader's own reading mode in the viewer flags. */
enum class PreferredReadingMode(val code: Int) {
    RightToLeft(0),
    LeftToRight(1),
    LongStrip(2),
    ;

    companion object {
        fun fromCode(code: Int): PreferredReadingMode? =
            RustWave2.preferredReadingModeFromCode(code)?.let { box -> box.value?.let { name -> entries.firstOrNull { it.name == name } } }
                ?: entries.find { it.code == code }
    }
}
