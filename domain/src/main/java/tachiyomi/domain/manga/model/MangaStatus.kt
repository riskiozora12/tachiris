package tachiyomi.domain.manga.model

import tachiyomi.core.common.util.system.RustWave2

enum class MangaStatus(val code: Int) {
    Unknown(0),
    Ongoing(1),
    Completed(2),
    Licensed(3),
    PublishingFinished(4),
    Cancelled(5),
    OnHiatus(6),
    Dropped(7),
    Upcoming(8),
    ;

    companion object {
        fun fromCode(code: Int): MangaStatus =
            RustWave2.mangaStatusFromCode(code)?.let { name -> entries.firstOrNull { it.name == name } }
                ?: entries.find { it.code == code } ?: Unknown
    }
}
