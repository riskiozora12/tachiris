package eu.kanade.tachiyomi.ui.reader

import android.graphics.Bitmap
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * SY-specific file
 *
 * On-device OCR (ML Kit, bundled models) plus on-device translation
 * (ML Kit Translate; its language models download once, then work
 * offline). Nothing leaves the phone.
 */
object OcrTranslator {

    data class Result(
        val original: String,
        val translated: String,
        val sourceLanguage: String,
    )

    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { continuation.resume(it) }
        addOnFailureListener { continuation.resumeWithException(it) }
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

    /** Script-based guess for the translation source language. */
    fun detectLanguage(text: String, languageHint: String?): String {
        val kana = text.count { it in '\u3040'..'\u30FF' }
        val hangul = text.count { it in '\uAC00'..'\uD7AF' }
        val han = text.count { it in '\u4E00'..'\u9FFF' }
        return when {
            kana > 0 -> TranslateLanguage.JAPANESE
            hangul > han -> TranslateLanguage.KOREAN
            han > 0 -> TranslateLanguage.CHINESE
            languageHint?.startsWith("id") == true -> TranslateLanguage.INDONESIAN
            else -> TranslateLanguage.ENGLISH
        }
    }

    suspend fun ocrAndTranslate(
        bitmap: Bitmap,
        languageHint: String?,
        targetLanguage: String,
        onDownloadingModel: () -> Unit = {},
    ): Result {
        val recognizer = recognizerFor(languageHint)
        val text = try {
            recognizer.process(InputImage.fromBitmap(bitmap, 0)).awaitTask().text.trim()
        } finally {
            recognizer.close()
        }
        if (text.isEmpty()) return Result("", "", detectLanguage(text, languageHint))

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
            onDownloadingModel()
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).awaitTask()
            val translated = translator.translate(text).awaitTask()
            return Result(text, translated, sourceLanguage)
        } finally {
            translator.close()
        }
    }
}
