package eu.kanade.tachiyomi.ui.reader

import com.google.mlkit.nl.translate.TranslateLanguage
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Test
import java.io.File

/**
 * SY-specific file
 */
class OcrTranslatorTest {

    @Test
    fun `release shrink keeps ML Kit registrar constructors`() {
        // ML Kit discovers its components by instantiating the registrars
        // named in manifest meta-data through reflection. The consumer rule
        // shipped by firebase-components keeps only the registrar class
        // names, so R8 removed their default constructors from the 2.1.0
        // APK and TextRecognition.getClient failed with a null internal
        // component (zzo.zza) on device.
        val rules = listOf(
            File("proguard-rules.pro"),
            File("app/proguard-rules.pro"),
        ).first { it.isFile }.readText()

        rules.contains(
            "-keep class * implements com.google.firebase.components.ComponentRegistrar {",
        ) shouldBe true
        rules.contains("<init>();") shouldBe true
    }

    @Test
    fun `detects translation source language from script`() {
        OcrTranslator.detectLanguage("LET ME GO OVER IT", "en") shouldBe
            TranslateLanguage.ENGLISH
        OcrTranslator.detectLanguage("行くぞ", "ja") shouldBe
            TranslateLanguage.JAPANESE
        OcrTranslator.detectLanguage("가자", "ko") shouldBe
            TranslateLanguage.KOREAN
        OcrTranslator.detectLanguage("走吧", "zh") shouldBe
            TranslateLanguage.CHINESE
        OcrTranslator.detectLanguage("Ayo pergi", "id") shouldBe
            TranslateLanguage.INDONESIAN
        OcrTranslator.detectLanguage("", null) shouldBe
            TranslateLanguage.ENGLISH
    }

    @Test
    fun `out of memory becomes a failure message instead of a crash`() {
        // A-01: decoding a huge page throws OutOfMemoryError, which is an
        // Error, not an Exception, so the old catch missed it.
        OcrTranslator.failureMessage(OutOfMemoryError("bitmap")) shouldBe
            "Memori tidak cukup untuk OCR halaman ini"
        OcrTranslator.failureMessage(IllegalStateException("nope")) shouldBe "nope"
    }

    @Test
    fun `hint language is used instead of assuming English`() {
        // C5-02: these all used to come back ENGLISH.
        OcrTranslator.detectLanguage("No puedo creerlo, vamonos", "es") shouldBe
            TranslateLanguage.SPANISH
        OcrTranslator.detectLanguage("Je ne sais pas", "fr") shouldBe
            TranslateLanguage.FRENCH
        OcrTranslator.detectLanguage("Vamos embora agora", "pt-BR") shouldBe
            TranslateLanguage.PORTUGUESE
        OcrTranslator.detectLanguage("Privet mir", "ru") shouldBe
            TranslateLanguage.RUSSIAN
        OcrTranslator.translateLanguageForHint("xx-unknown") shouldBe null
        OcrTranslator.translateLanguageForHint(null) shouldBe null
        OcrTranslator.translateLanguageForHint("") shouldBe null
    }

    @Test
    fun `single foreign character does not flip the page language`() {
        // C5-09 failure cases.
        OcrTranslator.detectLanguage("Hello \u30A2", "en") shouldBe
            TranslateLanguage.ENGLISH
        OcrTranslator.detectLanguage("\u884C", "ja") shouldBe
            TranslateLanguage.JAPANESE
        OcrTranslator.detectLanguage("\uC548\uB155 \u6F22\u5B57\u6F22\u5B57\u6F22\u5B57", "ko") shouldBe
            TranslateLanguage.KOREAN
        // Kanji-only with a Japanese hint is Japanese, not Chinese.
        OcrTranslator.detectLanguage("\u884C\u304F\u305E\u884C\u304F", "ja") shouldBe
            TranslateLanguage.JAPANESE
    }

    @Test
    fun `unsupported scripts are named instead of no-text`() {
        OcrTranslator.hasUnsupportedScript("hi") shouldBe true
        OcrTranslator.hasUnsupportedScript("ar") shouldBe true
        OcrTranslator.hasUnsupportedScript("th") shouldBe true
        OcrTranslator.hasUnsupportedScript("ja") shouldBe false
        OcrTranslator.hasUnsupportedScript("es") shouldBe false
        OcrTranslator.hasUnsupportedScript(null) shouldBe false
    }

    @Test
    fun `tall strip keeps its width when sampled for OCR`() {
        // C5-03: 800x10000 used to sample by 8 down to 100px wide.
        OcrTranslator.ocrSampleSize(800, 10000) shouldBe 2
        OcrTranslator.ocrSampleSize(1080, 19200) shouldBe 2
        OcrTranslator.ocrSampleSize(2000, 3000) shouldBe 1
        OcrTranslator.ocrSampleSize(4000, 3000) shouldBe 2
        OcrTranslator.ocrSampleSize(0, 0) shouldBe 1
        OcrTranslator.ocrSampleSize(-1, 100) shouldBe 1
    }

    @Test
    fun `cancellation and unexpected errors keep propagating`() {
        OcrTranslator.failureMessage(CancellationException()) shouldBe null
        OcrTranslator.failureMessage(StackOverflowError()) shouldBe null
    }
}
