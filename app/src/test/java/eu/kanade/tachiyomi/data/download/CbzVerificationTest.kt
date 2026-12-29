package eu.kanade.tachiyomi.data.download

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class CbzVerificationTest {

    private val expected = mapOf("001.jpg" to 100L, "002.jpg" to 200L, "ComicInfo.xml" to 50L)

    @Test
    fun `complete archive passes`() {
        verifyCbzEntries(expected, expected.toList())
    }

    @Test
    fun `empty archive fails`() {
        assertThrows(IllegalStateException::class.java) {
            verifyCbzEntries(expected, emptyList())
        }
    }

    @Test
    fun `missing page fails`() {
        assertThrows(IllegalStateException::class.java) {
            verifyCbzEntries(expected, listOf("001.jpg" to 100L, "ComicInfo.xml" to 50L))
        }
    }

    @Test
    fun `truncated page fails`() {
        assertThrows(IllegalStateException::class.java) {
            verifyCbzEntries(
                expected,
                listOf("001.jpg" to 100L, "002.jpg" to 199L, "ComicInfo.xml" to 50L),
            )
        }
    }

    @Test
    fun `extra entry fails`() {
        assertThrows(IllegalStateException::class.java) {
            verifyCbzEntries(expected, expected.toList() + ("003.jpg" to 10L))
        }
    }

    @Test
    fun `no expected pages fails`() {
        assertThrows(IllegalStateException::class.java) {
            verifyCbzEntries(emptyMap(), emptyList())
        }
    }
}
