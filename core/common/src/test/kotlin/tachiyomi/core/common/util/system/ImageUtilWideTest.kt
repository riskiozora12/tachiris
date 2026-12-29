package tachiyomi.core.common.util.system

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 *
 * G4-01: wide detection runs on the native decoder's header size (AVIF/
 * JXL/JP2 included); an unknown size is never wide, so an undecodable
 * header cannot trigger a split/rotate of a page nobody could size.
 */
class ImageUtilWideTest {

    @Test
    fun `wide spread is wide, portrait and square are not`() {
        ImageUtil.isWideSize(4000 to 3000) shouldBe true
        ImageUtil.isWideSize(3000 to 4000) shouldBe false
        ImageUtil.isWideSize(3000 to 3000) shouldBe false
    }

    @Test
    fun `unknown size is never wide`() {
        ImageUtil.isWideSize(null) shouldBe false
    }
}
