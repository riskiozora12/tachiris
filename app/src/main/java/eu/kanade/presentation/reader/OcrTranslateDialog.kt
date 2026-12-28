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
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(SYMR.strings.ocr_translate)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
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
                    is ReaderViewModel.OcrState.Failed -> Text(
                        text = stringResource(SYMR.strings.ocr_failed, ocrState.message),
                        color = MaterialTheme.colorScheme.error,
                    )
                    is ReaderViewModel.OcrState.Done -> {
                        if (ocrState.original.isEmpty()) {
                            Text(text = stringResource(SYMR.strings.ocr_no_text))
                        } else {
                            SelectionContainer {
                                Column {
                                    Text(
                                        text = stringResource(SYMR.strings.ocr_translated),
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Text(text = ocrState.translated)
                                    Text(
                                        text = stringResource(SYMR.strings.ocr_original),
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.padding(top = 12.dp),
                                    )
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
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}
