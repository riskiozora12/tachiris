package eu.kanade.tachiyomi.data.sync.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.FileNotFoundException

/**
 * SY-specific file
 */
class GoogleDriveClientSecretsTest {

    @Test
    fun `missing client secrets asset disables google drive instead of crashing`() {
        val secrets = loadGoogleClientSecrets {
            throw FileNotFoundException("client_secrets.json")
        }

        assertNull(secrets)
    }

    @Test
    fun `present client secrets asset is parsed`() {
        val json = """
            {"installed":{"client_id":"test-id","client_secret":"test-secret"}}
        """.trimIndent()

        val secrets = loadGoogleClientSecrets { json.byteInputStream() }

        assertEquals("test-id", secrets?.installed?.clientId)
    }
}
