package eu.kanade.presentation.util

import tachiyomi.core.common.util.system.RustWave2
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols

private val formatter = DecimalFormat(
    "#.###",
    DecimalFormatSymbols().apply { decimalSeparator = '.' },
)

fun formatChapterNumber(chapterNumber: Double): String {
    return RustWave2.formatChapterNumberDisplay(chapterNumber) ?: formatter.format(chapterNumber)
}
