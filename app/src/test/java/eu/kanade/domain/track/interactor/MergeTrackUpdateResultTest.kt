package eu.kanade.domain.track.interactor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Instant
import eu.kanade.tachiyomi.data.database.models.Track as DbTrack
import tachiyomi.domain.track.model.Track as DomainTrack

/**
 * SY-specific file
 *
 * P16-201 failure cases: TrackChapter used to persist the pre-update snapshot,
 * losing COMPLETED/finish-date/library_id produced by tracker update().
 */
class MergeTrackUpdateResultTest {

    private val before = DomainTrack(
        id = 11,
        mangaId = 22,
        trackerId = 1,
        remoteId = 33,
        libraryId = null,
        title = "Title",
        lastChapterRead = 10.0,
        totalChapters = 10,
        status = 1, // READING
        score = 8.0,
        remoteUrl = "https://example.invalid/manga/33",
        startDate = Instant.fromEpochMilliseconds(1_000),
        finishDate = null,
        private = true,
    )

    @Test
    fun `completed status finish date and healed library id are persisted`() {
        // AniList-style: update() mutated the DbTrack it was given.
        val result = DbTrack.create(1).apply {
            id = 11
            manga_id = 22
            remote_id = 33
            library_id = 99
            title = "Title"
            last_chapter_read = 10.0
            total_chapters = 10
            status = 2 // COMPLETED
            score = 8.0
            tracking_url = "https://example.invalid/manga/33"
            started_reading_date = 1_000
            finished_reading_date = 5_000
            private = true
        }

        val merged = mergeTrackUpdateResult(before, result)

        assertEquals(2L, merged.status)
        assertEquals(Instant.fromEpochMilliseconds(5_000), merged.finishDate)
        assertEquals(99L, merged.libraryId)
        assertEquals(11L, merged.id)
        assertEquals(22L, merged.mangaId)
    }

    @Test
    fun `freshly parsed result with blank identity does not wipe local data`() {
        // Hikka-style: update() returns a new track parsed from the response,
        // with no local id/manga/title/url and default score/private.
        val result = DbTrack.create(1).apply {
            status = 2
            last_chapter_read = 10.0
            finished_reading_date = 5_000
        }

        val merged = mergeTrackUpdateResult(before, result)

        assertEquals(2L, merged.status)
        assertEquals(Instant.fromEpochMilliseconds(5_000), merged.finishDate)
        assertEquals(11L, merged.id)
        assertEquals(22L, merged.mangaId)
        assertEquals(33L, merged.remoteId)
        assertEquals("Title", merged.title)
        assertEquals("https://example.invalid/manga/33", merged.remoteUrl)
        assertEquals(10L, merged.totalChapters)
        assertEquals(8.0, merged.score)
        assertTrue(merged.private)
        assertEquals(Instant.fromEpochMilliseconds(1_000), merged.startDate)
    }

    @Test
    fun `progress never moves backwards from server truncation`() {
        val result = DbTrack.create(1).apply {
            status = 1
            last_chapter_read = 9.0
        }

        assertEquals(10.0, mergeTrackUpdateResult(before, result).lastChapterRead)
    }
}
