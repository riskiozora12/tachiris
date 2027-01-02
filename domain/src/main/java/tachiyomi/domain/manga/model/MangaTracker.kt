package tachiyomi.domain.manga.model
import tachiyomi.core.common.util.system.RustWave5

/** A tracker whose ids mean the same everywhere, for a manga's id on it. */
enum class MangaTracker(val key: String) {
    AniList("anilist"),
    Bangumi("bangumi"),
    Comick("comick"),
    Hikka("hikka"),
    Kitsu("kitsu"),
    MangaBaka("mangabaka"),
    MangaUpdates("mangaupdates"),
    MyAnimeList("myanimelist"),
    Shikimori("shikimori"),
    AnimePlanet("animeplanet"),
    NovelUpdates("novelupdates"),
    ;

    companion object {
        fun fromKey(key: String): MangaTracker? =
            // SY -->
            RustWave5.mangaTrackerNameFromKey(key)?.value
                ?.let { name -> entries.firstOrNull { it.name == name } }
                ?: entries.find { it.key == key }
            // SY <--
    }
}
