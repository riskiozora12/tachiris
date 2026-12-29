package eu.kanade.presentation.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * SY-specific file
 */
@Composable
fun OcrTranslateDialog(
    ocrState: ReaderViewModel.OcrState,
    onDismissRequest: () -> Unit,
    // SY --> answer to the model-download consent state (C5-01)
    onConfirmModelDownload: (Boolean) -> Unit = {},
    // SY <--
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(SYMR.strings.ocr_translate)) },
        text = {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                when (ocrState) {
                    ReaderViewModel.OcrState.Idle,
                    ReaderViewModel.OcrState.Running,
                    -> {
                        CircularProgressIndicator()
                        Text(text = stringResource(SYMR.strings.ocr_running))
                    }
                    ReaderViewModel.OcrState.DownloadingModel -> {
                        CircularProgressIndicator()
                        Text(text = stringResource(SYMR.strings.ocr_downloading_model))
                    }
                    // SY --> consent with size, source, metered warning and
                    // the ML Kit metrics disclosure before any download
                    // (C5-01/C5-05)
                    is ReaderViewModel.OcrState.ConfirmModelDownload -> {
                        val languageName = java.util.Locale.forLanguageTag(ocrState.sourceLanguage)
                            .getDisplayLanguage(java.util.Locale.getDefault())
                            .ifEmpty { ocrState.sourceLanguage }
                        Text(
                            text = stringResource(
                                SYMR.strings.ocr_model_consent_message,
                                languageName,
                            ),
                        )
                        if (ocrState.metered) {
                            Text(
                                text = stringResource(SYMR.strings.ocr_model_consent_metered),
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                    // SY <--
                    is ReaderViewModel.OcrState.Failed -> Text(
                        text = stringResource(SYMR.strings.ocr_failed, ocrState.message),
                        color = MaterialTheme.colorScheme.error,
                    )
                    is ReaderViewModel.OcrState.Done -> {
                        if (ocrState.original.isEmpty()) {
                            Text(text = stringResource(SYMR.strings.ocr_no_text))
                        } else if (ocrState.modelDeclined) {
                            // SY --> declined download: original only, said plainly
                            SelectionContainer {
                                Column {
                                    Text(text = stringResource(SYMR.strings.ocr_model_declined))
                                    Text(
                                        text = stringResource(SYMR.strings.ocr_original),
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.padding(top = 12.dp),
                                    )
                                    Text(text = ocrState.original)
                                }
                            }
                            // SY <--
                        } else {
                            SelectionContainer {
                                Column {
                                    Text(
                                        text = stringResource(SYMR.strings.ocr_translated),
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.semantics { heading() },
                                    )
                                    Text(text = ocrState.translated)
                                    if (ocrState.original != ocrState.translated) {
                                        Text(
                                            text = stringResource(SYMR.strings.ocr_original),
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier.padding(top = 12.dp),
                                        )
                                    }
                                    if (ocrState.original != ocrState.translated) {
                                        Text(
                                            text = ocrState.original,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            // SY --> Download/Cancel while consent is pending (C5-01)
            if (ocrState is ReaderViewModel.OcrState.ConfirmModelDownload) {
                TextButton(onClick = { onConfirmModelDownload(true) }) {
                    Text(text = stringResource(SYMR.strings.ocr_model_download))
                }
            } else {
                TextButton(onClick = onDismissRequest) {
                    Text(
                        text = stringResource(
                            if (ocrState is ReaderViewModel.OcrState.Running ||
                                ocrState is ReaderViewModel.OcrState.DownloadingModel
                            ) {
                                MR.strings.action_cancel
                            } else {
                                MR.strings.action_ok
                            },
                        ),
                    )
                }
            }
            // SY <--
        },
        // SY -->
        dismissButton = if (ocrState is ReaderViewModel.OcrState.ConfirmModelDownload) {
            {
                TextButton(onClick = { onConfirmModelDownload(false) }) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            }
        } else {
            null
        },
        // SY <--
    )
}
