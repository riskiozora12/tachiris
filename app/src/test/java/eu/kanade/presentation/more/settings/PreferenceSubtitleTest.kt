package eu.kanade.presentation.more.settings

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */

class PreferenceSubtitleTest {

    // C7-01: the exact crashing shape — literal % in a translated subtitle
    // with no placeholder, formatted with the entry value "80%".
    @Test
    fun `literal percent without placeholder does not crash`() {
        formatPreferenceSubtitle("80% es un término medio", "80%") shouldBe "80% es un término medio"
        formatPreferenceSubtitle("80% はバランスが良い", "80%") shouldBe "80% はバランスが良い"
        formatPreferenceSubtitle("80% - це хороший компроміс", "80%") shouldBe "80% - це хороший компроміс"
    }

    @Test
    fun `escaped percent collapses to one`() {
        formatPreferenceSubtitle("80%% is a good median", "80%") shouldBe "80% is a good median"
    }

    @Test
    fun `placeholder subtitles are still formatted`() {
        formatPreferenceSubtitle("%s", "80%") shouldBe "80%"
        formatPreferenceSubtitle("Quality: %1\$s", "80%") shouldBe "Quality: 80%"
    }

    @Test
    fun `null subtitle stays null`() {
        formatPreferenceSubtitle(null, "80%") shouldBe null
    }
}
