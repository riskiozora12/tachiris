package eu.kanade.tachiyomi.data.track.mangaupdates.dto

import eu.kanade.tachiyomi.data.database.models.Track
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class MUListItem(
    val series: MUSeries? = null,
    @SerialName("list_id")
    val listId: Long? = null,
    val status: MUStatus? = null,
    val priority: Int? = null,
) {
    fun copyTo(track: Track): Track {
        // P22-TRK-05: Wish List is only a status; it must not erase the
        // chapter progress stored on the web. A missing list_id means
        // "not in a list", not Reading.
        val list = listId ?: throw IllegalStateException(
            "MangaUpdates entry is not in any list",
        )
        return track.apply {
            this.status = list
            this.last_chapter_read = this@MUListItem.status?.chapter?.toDouble()
                ?: this.last_chapter_read
        }
    }
}
