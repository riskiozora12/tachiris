package eu.kanade.tachiyomi.data.backup.create.creators

import io.kotest.matchers.shouldBe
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
    fun `ordinary keys are not sensitive`() {
        PreferenceBackupCreator.isSensitiveKey("sync_client_host") shouldBe false
        PreferenceBackupCreator.isSensitiveKey("theme_mode") shouldBe false
        PreferenceBackupCreator.isSensitiveKey("download_threads") shouldBe false
    }
}
