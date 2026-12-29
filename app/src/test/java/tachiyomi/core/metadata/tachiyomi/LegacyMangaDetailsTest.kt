package tachiyomi.core.metadata.tachiyomi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class LegacyMangaDetailsTest {

    @Test
    fun `legacy details with only known fields parse`() {
        val details = parseLegacyMangaDetails(
            """{"title":"Judul","author":"Penulis","genre":["Aksi"],"status":1}""",
        )

        assertEquals("Judul", details?.title)
        assertEquals("Penulis", details?.author)
        assertEquals(listOf("Aksi"), details?.genre)
        assertEquals(1, details?.status)
    }

    @Test
    fun `foreign json object is not legacy details`() {
        assertNull(parseLegacyMangaDetails("""{"foo":1}"""))
    }

    @Test
    fun `foreign json with a title and unknown fields is not legacy details`() {
        assertNull(parseLegacyMangaDetails("""{"title":"Judul","rating":5,"source":"other-app"}"""))
    }

    @Test
    fun `empty and all-null objects are not legacy details`() {
        assertNull(parseLegacyMangaDetails("""{}"""))
        assertNull(parseLegacyMangaDetails("""{"title":null,"author":null}"""))
    }

    @Test
    fun `non-object and malformed json are not legacy details`() {
        assertNull(parseLegacyMangaDetails("""[{"title":"Judul"}]"""))
        assertNull(parseLegacyMangaDetails("""{"title":"""))
        assertNull(parseLegacyMangaDetails(""))
    }

    @Test
    fun `known fields with wrong types are not legacy details`() {
        assertNull(parseLegacyMangaDetails("""{"genre":"Aksi"}"""))
        assertNull(parseLegacyMangaDetails("""{"status":"ongoing"}"""))
    }
}
