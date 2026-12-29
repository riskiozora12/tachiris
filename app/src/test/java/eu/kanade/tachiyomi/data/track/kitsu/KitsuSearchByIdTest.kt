package eu.kanade.tachiyomi.data.track.kitsu

import eu.kanade.tachiyomi.data.track.BaseTracker
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 *
 * P16-204 regression lock: Kitsu must declare its own searchById. Inheriting
 * BaseTracker's version throws NotImplementedError, which silently disabled
 * auto-bind from source metadata (kitsuId) and fell back to manual search.
 * The lookup itself delegates to KitsuApi.getMangaDetails, already exercised
 * by the "id:" search prefix; it needs a live account/server to test further.
 */
class KitsuSearchByIdTest {

    @Test
    fun `kitsu overrides searchById instead of inheriting the throwing base`() {
        val declared = Kitsu::class.java.declaredMethods.map { it.name }
        assertTrue("searchById" in declared, "Kitsu must override searchById, declared: $declared")
        assertTrue(
            BaseTracker::class.java.declaredMethods.any { it.name == "searchById" },
            "precondition: base implementation exists (and throws)",
        )
    }
}
