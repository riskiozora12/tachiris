package eu.kanade.tachiyomi.util.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class DiskUtilAudit19Test {

    @Test
    fun `P19-805 non-ascii hex does not collide with literal ascii title`() {
        val encoded = DiskUtil.buildValidFilename("é", disallowNonAscii = true)
        val literal = DiskUtil.buildValidFilename("c3a9", disallowNonAscii = true)
        assertNotEquals(encoded, literal)
        assertEquals("_xc3a9_", encoded)
    }

    @Test
    fun `P19-805 underscore escape keeps encoding unambiguous`() {
        val encoded = DiskUtil.buildValidFilename("é", disallowNonAscii = true)
        val literalMarker = DiskUtil.buildValidFilename("_xc3a9_", disallowNonAscii = true)
        assertNotEquals(encoded, literalMarker)
    }

    @Test
    fun `P19-805 legacy form still available for lookup`() {
        assertEquals("c3a9", DiskUtil.buildValidFilenameLegacyHex("é"))
    }
}
