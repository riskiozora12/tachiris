package eu.kanade.tachiyomi.data.backup

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AutomaticBackupsTest {

    @Test
    fun `only non-empty backup files, newest first, duplicates collapsed`() {
        val entries = automaticBackupEntries(
            listOf(
                AutomaticBackupEntry("u1", "a_2027-01-01.tachibk", 100, 10),
                AutomaticBackupEntry("u2", "a_2027-01-02.tachibk.enc", 200, 20),
                AutomaticBackupEntry("u3", "a_2027-01-02.tachibk.enc", 200, 20),
                AutomaticBackupEntry("u4", "empty.tachibk", 0, 30),
                AutomaticBackupEntry("u5", "notes.txt", 50, 40),
                AutomaticBackupEntry("u6", "broken.tachibk", -1, 50),
            ),
        )
        entries.map { it.uri } shouldBe listOf("u2", "u1")
    }

    @Test
    fun `empty folder yields empty list, not a crash`() {
        automaticBackupEntries(emptyList()) shouldBe emptyList()
    }
}
