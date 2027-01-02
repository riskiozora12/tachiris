package tachiyomi.domain.manga.model

import tachiyomi.core.common.util.system.RustWave2

enum class ContentRating(val code: Int) {
    Everyone(0),
    Teen(1),
    Mature(2),
    Adults(3),
    ;

    companion object {
        fun fromCode(code: Int): ContentRating? =
            RustWave2.contentRatingFromCode(code)?.let { box -> box.value?.let { name -> entries.firstOrNull { it.name == name } } }
                ?: entries.find { it.code == code }
    }
}
