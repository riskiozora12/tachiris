package eu.kanade.domain.track.interactor

import eu.kanade.tachiyomi.data.database.models.TrackImpl
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */

class TrackChapterProgressTest {

    // 5-01: remote ahead of the chapter just read -> never push backwards.
    @Test
    fun `chapter behind refreshed remote progress is not pushed`() {
        shouldPushChapterProgress(remoteLastChapterRead = 50.0, chapterNumber = 11.0) shouldBe false
        shouldPushChapterProgress(remoteLastChapterRead = 50.0, chapterNumber = 50.0) shouldBe false
    }

    @Test
    fun `chapter beyond refreshed remote progress is pushed`() {
        shouldPushChapterProgress(remoteLastChapterRead = 50.0, chapterNumber = 51.0) shouldBe true
        shouldPushChapterProgress(remoteLastChapterRead = 0.0, chapterNumber = 1.0) shouldBe true
    }

    // 5-02: bind copies personal fields from remote, private included.
    @Test
    fun `copyPersonalFrom keeps the remote private flag by default`() {
        val remote = TrackImpl().apply {
            private = true
            last_chapter_read = 50.0
        }
        val local = TrackImpl().apply { private = false }
        local.copyPersonalFrom(remote)
        local.private shouldBe true
        local.last_chapter_read shouldBe 50.0
    }
}
