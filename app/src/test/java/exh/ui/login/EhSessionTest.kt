package exh.ui.login

import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class EhSessionTest {

    @Test
    fun `logout expires the session cookies on every eh host`() {
        val expired = EhSession.expiredCookies()
        for (host in EhSession.hosts) {
            for (name in listOf("ipb_member_id", "ipb_pass_hash", "igneous")) {
                expired shouldContain ("https://$host/" to "$name=; Max-Age=0; Path=/")
            }
        }
        // Nothing outside EH hosts is touched
        expired.all { (url, _) -> EhSession.hosts.any { url == "https://$it/" } } shouldBe true
        expired.all { (_, header) -> "Max-Age=0" in header } shouldBe true
    }
}
