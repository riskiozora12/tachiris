package eu.kanade.tachiyomi.data.backup.restore.restorers

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PreferenceRestorerTest {

    @Test
    fun `canonical source preference keys are accepted`() {
        PreferenceRestorer.isValidSourcePreferenceKey("source_0") shouldBe true
        PreferenceRestorer.isValidSourcePreferenceKey("source_6969") shouldBe true
        PreferenceRestorer.isValidSourcePreferenceKey("source_7719798645438596394") shouldBe true
        PreferenceRestorer.isValidSourcePreferenceKey("source_-1") shouldBe true
    }

    @Test
    fun `app and internal preference files are rejected`() {
        // P12-101: restoring source settings alone must not be able to write
        // into the app's own (private) preferences or internal stores.
        PreferenceRestorer.isValidSourcePreferenceKey(
            "eu.kanade.tachiyomi.sy.rust_preferences",
        ) shouldBe false
        PreferenceRestorer.isValidSourcePreferenceKey("tracking_queue") shouldBe false
        PreferenceRestorer.isValidSourcePreferenceKey("active_downloads") shouldBe false
        PreferenceRestorer.isValidSourcePreferenceKey("chapters_to_delete") shouldBe false
    }

    @Test
    fun `non canonical source keys are rejected`() {
        PreferenceRestorer.isValidSourcePreferenceKey("") shouldBe false
        PreferenceRestorer.isValidSourcePreferenceKey("source_") shouldBe false
        PreferenceRestorer.isValidSourcePreferenceKey("source_abc") shouldBe false
        PreferenceRestorer.isValidSourcePreferenceKey("source_01") shouldBe false
        PreferenceRestorer.isValidSourcePreferenceKey("source_+1") shouldBe false
        PreferenceRestorer.isValidSourcePreferenceKey("source_1 ") shouldBe false
        PreferenceRestorer.isValidSourcePreferenceKey(" source_1") shouldBe false
        PreferenceRestorer.isValidSourcePreferenceKey("source_1_preferences") shouldBe false
        PreferenceRestorer.isValidSourcePreferenceKey("../source_1") shouldBe false
        // Beyond Long range: never produced by "source_$id".
        PreferenceRestorer.isValidSourcePreferenceKey("source_99999999999999999999") shouldBe false
    }
}
