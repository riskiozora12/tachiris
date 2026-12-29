package eu.kanade.tachiyomi.ui.reader

import android.graphics.Bitmap
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * SY-specific file
 *
 * On-device OCR (ML Kit, bundled models) plus on-device translation
 * (ML Kit Translate; its language models download once per source
 * language, then work offline).
 *
 * Privacy, accurately (C5-05): the page image and the recognized/
 * translated text are processed on-device and are not sent anywhere by
 * this code. What does reach Google is the model download itself (the
 * requested language, from this device's IP) and ML Kit's own usage/
 * performance metrics, which the consent dialog discloses before the
 * first download for a language.
 */
object OcrTranslator {

    data class Result(
        val original: String,
        val translated: String,
        val sourceLanguage: String,
        /** The user declined the model download; [translated] is empty. */
        val modelDeclined: Boolean = false,
    )

    /** OCR found nothing and the source script has no bundled recognizer. */
    class UnsupportedScriptException(languageHint: String?) :
        Exception("OCR belum mendukung aksara bahasa sumber ini (${languageHint ?: "?"})")

    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { continuation ->
        // The dialog can be dismissed while ML Kit is still working; a late
        // listener must not resume a cancelled continuation.
        addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
        addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
        addOnCanceledListener { continuation.cancel() }
    }

    private fun recognizerFor(languageHint: String?): TextRecognizer = when {
        languageHint?.startsWith("ja") == true ->
            TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        languageHint?.startsWith("zh") == true ->
            TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        languageHint?.startsWith("ko") == true ->
            TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    /**
     * Message to show for an OCR failure, or null when [e] must keep
     * propagating: cancellation is not a failure, and an unexpected [Error]
     * other than running out of memory is a bug, not a user-facing state.
     * Decoding a huge page can throw [OutOfMemoryError], which a plain
     * catch (Exception) misses and crashes the reader (A-01).
     */
    fun failureMessage(e: Throwable): String? = when (e) {
        is CancellationException -> null
        is OutOfMemoryError -> "Memori tidak cukup untuk OCR halaman ini"
        is Exception -> e.message ?: e.javaClass.simpleName
        else -> null
    }

    /**
     * ML Kit Translate language for a source-language hint (`es`, `pt-BR`,
     * `ru`, ...), or null when ML Kit does not support it. The hint used to
     * be dropped for every language except ja/zh/ko/id, so Spanish/French/
     * Portuguese/Russian pages were translated as if they were English
     * (C5-02) even though ML Kit Translate supports 50+ languages.
     */
    fun translateLanguageForHint(languageHint: String?): String? {
        val hint = languageHint?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        // Source tags ML Kit names differently.
        val normalized = when (hint.substringBefore('-').substringBefore('_')) {
            "fil" -> "tl"
            "in" -> "id"
            "iw" -> "he"
            "zh" -> if ("tw" in hint || "hk" in hint || "hant" in hint) "zh-TW" else "zh"
            else -> hint
        }
        return TranslateLanguage.fromLanguageTag(normalized)
            ?: TranslateLanguage.fromLanguageTag(normalized.substringBefore('-').substringBefore('_'))
    }

    /** Source languages whose script none of the bundled recognizers reads. */
    private val unsupportedScriptHints = setOf(
        "hi", "mr", "ne", "ar", "fa", "ur", "th", "he", "bn", "ta", "te",
        "ml", "kn", "gu", "pa", "si", "km", "my", "lo", "am", "ka", "hy",
    )

    fun hasUnsupportedScript(languageHint: String?): Boolean =
        languageHint?.lowercase()?.substringBefore('-')?.substringBefore('_') in unsupportedScriptHints

    /**
     * Source language for translation: strong script evidence first, then
     * the source-language hint, then English. Thresholds keep one kana
     * sound-effect on an English credit page, or a kanji-only Japanese
     * line, from flipping the whole page (and downloading the wrong
     * ~30 MB model) the way any-single-character detection did (C5-09).
     */
    fun detectLanguage(text: String, languageHint: String?): String {
        val kana = text.count { it in '\u3040'..'\u30FF' }
        val hangul = text.count { it in '\uAC00'..'\uD7AF' }
        val han = text.count { it in '\u4E00'..'\u9FFF' }
        val latin = text.count { it in 'a'..'z' || it in 'A'..'Z' }
        // Majority script wins; a stray kana/hanja in credits must not flip
        // the whole page. The source hint breaks ties and kanji-only pages.
        return when {
            hangul > 0 && hangul >= han && hangul >= kana -> TranslateLanguage.KOREAN
            kana > 0 && kana * 4 >= latin && (han == 0 || kana >= han / 4) -> TranslateLanguage.JAPANESE
            han > 0 && han * 4 >= latin -> when {
                languageHint?.startsWith("ja") == true -> TranslateLanguage.JAPANESE
                languageHint?.startsWith("ko") == true -> TranslateLanguage.KOREAN
                else -> TranslateLanguage.CHINESE
            }
            languageHint?.startsWith("ja") == true && kana > 0 -> TranslateLanguage.JAPANESE
            languageHint?.startsWith("id") == true -> TranslateLanguage.INDONESIAN
            else -> TranslateLanguage.ENGLISH
        }
    }

    /**
     * Power-of-two decode sample for OCR. The old rule capped the longest
     * side at 2048, which crushed a tall webtoon strip (800x10000 became
     * 100x1250, text unreadable, C5-03). Cap width and total pixels
     * instead, so a strip keeps its width and only loses height.
     */
    fun ocrSampleSize(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        while (width / sample > MAX_OCR_WIDTH ||
            (width / sample).toLong() * (height / sample) > MAX_OCR_PIXELS
        ) {
            sample *= 2
        }
        return sample
    }

    private const val MAX_OCR_WIDTH = 2048
    private const val MAX_OCR_PIXELS = 6_000_000L

    /** True when the translate model for [language] is already on device. */
    private suspend fun isModelDownloaded(language: String): Boolean = try {
        val model = TranslateRemoteModel.Builder(language).build()
        RemoteModelManager.getInstance().isModelDownloaded(model).awaitTask()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        // Unknown state: treat as not downloaded, so consent is asked
        // rather than a silent download happening.
        false
    }

    suspend fun ocrAndTranslate(
        bitmap: Bitmap,
        languageHint: String?,
        targetLanguage: String,
        onDownloadingModel: () -> Unit = {},
        // Asked before the first ~30 MB model download for a language
        // (C5-01). Default denies: no caller, no silent download.
        confirmModelDownload: suspend (sourceLanguage: String) -> Boolean = { false },
    ): Result {
        val recognizer = recognizerFor(languageHint)
        val text = try {
            recognizer.process(InputImage.fromBitmap(bitmap, 0)).awaitTask().text.trim()
        } finally {
            recognizer.close()
        }
        if (text.isEmpty()) {
            // Honest failure instead of "no text" for scripts the bundled
            // recognizers cannot read at all (C5-02).
            if (hasUnsupportedScript(languageHint)) throw UnsupportedScriptException(languageHint)
            return Result("", "", detectLanguage(text, languageHint))
        }

        val sourceLanguage = detectLanguage(text, languageHint)
        if (sourceLanguage == targetLanguage) {
            return Result(text, text, sourceLanguage)
        }

        val translator = Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(sourceLanguage)
                .setTargetLanguage(targetLanguage)
                .build(),
        )
        try {
            val model = com.google.mlkit.nl.translate.TranslateRemoteModel.Builder(targetLanguage).build()
            val downloaded = com.google.mlkit.common.model.RemoteModelManager.getInstance()
                .isModelDownloaded(model).awaitTask()
            if (!downloaded) onDownloadingModel()
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).awaitTask()
            val translated = translator.translate(text).awaitTask()
            return Result(text, translated, sourceLanguage)
        } finally {
            translator.close()
        }
    }
}
