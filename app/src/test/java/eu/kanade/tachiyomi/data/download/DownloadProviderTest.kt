package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.util.lang.Hash.md5
import eu.kanade.tachiyomi.util.storage.DiskUtil
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.library.service.LibraryPreferences

class DownloadProviderTest {

    private fun provider(disallowNonAscii: Boolean): DownloadProvider {
        val preferences = LibraryPreferences(InMemoryPreferenceStore())
        preferences.disallowNonAsciiFilenames.set(disallowNonAscii)
        preferences.enableChapterNameHash.set(true)
        return DownloadProvider(mockk(relaxed = true), mockk(relaxed = true), preferences, mockk(relaxed = true))
    }

    private fun dirNameBefore0210(name: String, scanlator: String?, url: String, disallowNonAscii: Boolean): String {
        val dirName = if (scanlator.isNullOrBlank()) name else "${scanlator}_$name"
        return DiskUtil.buildValidFilename(dirName, DiskUtil.MAX_FILE_NAME_BYTES - 11, disallowNonAscii) +
            "_" + md5(url).take(6)
    }

    private fun dirName0210(name: String, scanlator: String?, url: String, disallowNonAscii: Boolean): String {
        return DiskUtil.buildValidFilename(scanlator!!) + "_" +
            DiskUtil.buildValidFilename(name, DiskUtil.MAX_FILE_NAME_BYTES - 11, disallowNonAscii) +
            "_" + md5(url).take(6)
    }

    @ParameterizedTest
    @MethodSource("chapters")
    fun `finds chapters downloaded before 0_21_0 and names new ones the same`(
        name: String,
        scanlator: String?,
        disallowNonAscii: Boolean,
    ) {
        val provider = provider(disallowNonAscii)
        val expected = dirNameBefore0210(name, scanlator, URL, disallowNonAscii)

        provider.getValidChapterDirNames(name, scanlator, URL).toList() shouldContain expected
        provider.getChapterDirName(name, scanlator, URL) shouldBe
            DiskUtil.buildValidFilename(
                if (scanlator.isNullOrBlank()) name else "${scanlator}_$name",
                DiskUtil.MAX_FILE_NAME_BYTES - 17,
                disallowNonAscii,
            ) + "_" + md5(URL).take(12)
    }

    @ParameterizedTest
    @MethodSource("chapters")
    fun `finds chapters downloaded by 0_21_0 and 0_21_1`(name: String, scanlator: String?, disallowNonAscii: Boolean) {
        if (scanlator.isNullOrBlank()) return

        provider(disallowNonAscii).getValidChapterDirNames(name, scanlator, URL).toList() shouldContain
            dirName0210(name, scanlator, URL, disallowNonAscii)
    }

    @ParameterizedTest
    @MethodSource("blankScanlators")
    fun `names chapters with a blank scanlator as ones without`(scanlator: String) {
        val provider = provider(disallowNonAscii = false)

        provider.getChapterDirName("Chapter 1", scanlator, URL) shouldBe
            provider.getChapterDirName("Chapter 1", null, URL)
        provider.getValidChapterDirNames("Chapter 1", scanlator, URL).toList() shouldBe
            provider.getValidChapterDirNames("Chapter 1", null, URL).toList()
    }

    @Test
    fun `manga dir names cover both non-ascii settings`() {
        // P10-701: cleanup matched folders against the non-ASCII-allowed name
        // only, so a hex-encoded folder of a library manga looked orphaned.
        // The expected hex is the UTF-8 of the title, written out by hand.
        val title = "進撃の巨人"
        val hexEncoded = "e980b2e69283e381aee5b7a8e4ba" + "ba"
        provider(disallowNonAscii = true).getMangaDirNames(title) shouldBe
            setOf(title, "_xe980b2__xe69283__xe381ae__xe5b7a8__xe4baba_", hexEncoded)
        provider(disallowNonAscii = false).getMangaDirNames(title) shouldBe
            setOf(title, "_xe980b2__xe69283__xe381ae__xe5b7a8__xe4baba_", hexEncoded)
        provider(disallowNonAscii = true).getMangaDirNames("One Piece") shouldBe setOf("One Piece")
    }

    @Test
    fun `dir names compare equal across unicode normalization and case`() {
        // Composed vs decomposed forms of the same non-ASCII chapter folder,
        // as different SAF providers hand them back.
        val composed = "Chapitre \u00e9t\u00e9_abc123"
        val decomposed = "Chapitre e\u0301te\u0301_abc123"
        normalizeDirName(composed) shouldBe normalizeDirName(decomposed)
        normalizeDirName("Chapter 1_ABC123") shouldBe normalizeDirName("chapter 1_abc123")
    }

    @Test
    fun `same title different manga get different folders, legacy name still valid`() {
        val provider = provider(disallowNonAscii = false)
        val first = provider.getMangaDirName("Same Title", "/manga/1", 42L)
        val second = provider.getMangaDirName("Same Title", "/manga/2", 42L)
        val otherSource = provider.getMangaDirName("Same Title", "/manga/1", 43L)

        (first != second) shouldBe true
        (first != otherSource) shouldBe true
        first shouldBe provider.getMangaDirName("Same Title", "/manga/1", 42L)
        // Downloads from before identity names are still found.
        provider.getValidMangaDirNames("Same Title", "/manga/1", 42L) shouldContain "Same Title"
        provider.getValidMangaDirNames("Same Title", "/manga/1", 42L).first() shouldBe first
        // No identity known: plain legacy name, unchanged.
        provider.getMangaDirName("Same Title") shouldBe "Same Title"
    }

    @Test
    fun `identity suffix fits filename limit for long titles`() {
        val provider = provider(disallowNonAscii = false)
        val name = provider.getMangaDirName("Long ".repeat(80), "/manga/1", 42L)
        (name.toByteArray().size <= DiskUtil.MAX_FILE_NAME_BYTES) shouldBe true
        name.endsWith("_" + md5("42|/manga/1").take(8)) shouldBe true
    }

    companion object {
        private const val URL = "/chapter/1"

        @JvmStatic
        fun blankScanlators() = listOf("", "  ")

        @JvmStatic
        fun chapters() = listOf(
            Arguments.of("Chapter 1", "Group", false),
            Arguments.of(" Chapter 1", "Group", false),
            Arguments.of(".Chapter 1", "Group", false),
            Arguments.of("Chapter 1", "Group ", false),
            Arguments.of("Chapter 1", "A/B ", false),
            Arguments.of("Chapter ".repeat(40), "Group", false),
            Arguments.of("Chapter 1", "翻訳グループ", true),
            Arguments.of(" Chapter 1", null, false),
        )
    }
}
