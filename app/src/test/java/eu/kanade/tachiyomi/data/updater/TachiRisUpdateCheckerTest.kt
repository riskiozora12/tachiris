package eu.kanade.tachiyomi.data.updater

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 *
 * U1/U3: update download URLs are bound to this repo's GitHub https
 * hosts, and version markers compare numerically.
 */
class TachiRisUpdateCheckerTest {

    @Test
    fun `own release and github redirect hosts are trusted`() {
        TachiRisUpdateChecker.isTrustedUpdateUrl(
            "https://github.com/riskiozora12/tachiris/releases/download/v2/tachirust.apk",
        ) shouldBe true
        TachiRisUpdateChecker.isTrustedUpdateUrl(
            "https://objects.githubusercontent.com/github-production-release-asset/1/x?sig=y",
        ) shouldBe true
        TachiRisUpdateChecker.isTrustedUpdateUrl(
            "https://release-assets.githubusercontent.com/github-production-release-asset/1/x",
        ) shouldBe true
    }

    @Test
    fun `cleartext, other hosts and other repos are rejected`() {
        TachiRisUpdateChecker.isTrustedUpdateUrl(
            "http://github.com/riskiozora12/tachiris/releases/download/v2/tachirust.apk",
        ) shouldBe false
        TachiRisUpdateChecker.isTrustedUpdateUrl("https://evil.example/tachirust.apk") shouldBe false
        TachiRisUpdateChecker.isTrustedUpdateUrl(
            "https://github.com/attacker/tachiris/releases/download/v2/tachirust.apk",
        ) shouldBe false
        TachiRisUpdateChecker.isTrustedUpdateUrl(
            "https://github.com.evil.example/riskiozora12/tachiris/x.apk",
        ) shouldBe false
        TachiRisUpdateChecker.isTrustedUpdateUrl("not a url") shouldBe false
        TachiRisUpdateChecker.isTrustedUpdateUrl(
            "https://user@github.com/riskiozora12/tachiris/x.apk",
        ) shouldBe false
    }

    @Test
    fun `version comparison is numeric per component`() {
        (TachiRisUpdateChecker.compareVersions("2.1.10", "2.1.9") > 0) shouldBe true
        (TachiRisUpdateChecker.compareVersions("2.0.0", "2.1.0") < 0) shouldBe true
        TachiRisUpdateChecker.compareVersions("2.1.0", "2.1.0") shouldBe 0
    }
}
