package eu.kanade.tachiyomi.data.backup.create.creators

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import tachiyomi.core.common.preference.Preference
import org.junit.jupiter.api.Test

class PreferenceBackupCreatorTest {

    @Test
    fun `syncyomi api key is sensitive`() {
        PreferenceBackupCreator.isSensitiveKey("sync_client_api_key") shouldBe true
    }

    @Test
    fun `credential shaped keys are sensitive`() {
        PreferenceBackupCreator.isSensitiveKey("source_password") shouldBe true
        PreferenceBackupCreator.isSensitiveKey("google_drive_access_token") shouldBe true
        PreferenceBackupCreator.isSensitiveKey("some_secret") shouldBe true
    }

    @Test
    fun `orphan source preference files are enumerated`() {
        val orphans = PreferenceBackupCreator.orphanSourcePreferenceKeys(
            listOf(
                "source_123.xml",
                "source_-456.xml",
                "source_789.xml",
                "eu.kanade.tachiyomi_preferences.xml",
                "source_abc.xml",
                "source_123.xml.bak",
            ),
            installedKeys = setOf("source_789"),
        )

        orphans.shouldContainExactly("source_-456", "source_123")
    }

    @Test
    fun `no orphan files means no orphan keys`() {
        PreferenceBackupCreator.orphanSourcePreferenceKeys(
            emptyList(),
            installedKeys = setOf("source_1"),
        ).shouldContainExactly()
    }

    @Test
    fun `disabled stores and hidden extensions ride along in backups`() {
        PreferenceBackupCreator.BACKUP_APP_STATE_KEYS shouldBe setOf(
            Preference.appStateKey("disabled_extension_stores"),
            Preference.appStateKey("hidden_extensions"),
        )
    }

    @Test
    fun `ordinary keys are not sensitive`() {
        PreferenceBackupCreator.isSensitiveKey("sync_client_host") shouldBe false
        PreferenceBackupCreator.isSensitiveKey("theme_mode") shouldBe false
        PreferenceBackupCreator.isSensitiveKey("download_threads") shouldBe false
    }
}
