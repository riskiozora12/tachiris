package eu.kanade.tachiyomi.ui.base.delegate

import android.content.Intent
import eu.kanade.tachiyomi.util.system.isBrowserScheme
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class DeferIntentUntilUnlockTest {

    @Test
    fun `side effect actions wait while locked`() {
        shouldDeferIntentUntilUnlock(Intent.ACTION_SEND, lockPending = true) shouldBe true
        shouldDeferIntentUntilUnlock(Intent.ACTION_VIEW, lockPending = true) shouldBe true
        shouldDeferIntentUntilUnlock(Intent.ACTION_SEARCH, lockPending = true) shouldBe true
        shouldDeferIntentUntilUnlock("eu.kanade.tachiyomi.SHOW_LIBRARY", lockPending = true) shouldBe true
        shouldDeferIntentUntilUnlock("eu.kanade.tachiyomi.SEARCH", lockPending = true) shouldBe true
    }

    @Test
    fun `nothing waits when unlocked and launcher never waits`() {
        shouldDeferIntentUntilUnlock(Intent.ACTION_SEND, lockPending = false) shouldBe false
        shouldDeferIntentUntilUnlock(Intent.ACTION_MAIN, lockPending = true) shouldBe false
        shouldDeferIntentUntilUnlock(null, lockPending = true) shouldBe false
    }

    @Test
    fun `only web schemes open in the browser`() {
        isBrowserScheme("https") shouldBe true
        isBrowserScheme("HTTP") shouldBe true
        isBrowserScheme("tel") shouldBe false
        isBrowserScheme("sms") shouldBe false
        isBrowserScheme("market") shouldBe false
        isBrowserScheme("tachiyomi") shouldBe false
        isBrowserScheme(null) shouldBe false
        isBrowserScheme("") shouldBe false
    }
}
