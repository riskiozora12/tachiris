package eu.kanade.tachiyomi.data.export

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.manga.model.Manga

object LibraryExporter {

    data class ExportOptions(
        val includeTitle: Boolean,
        val includeAuthor: Boolean,
        val includeArtist: Boolean,
    )

    suspend fun exportToCsv(
        context: Context,
        uri: Uri,
        favorites: List<Manga>,
        options: ExportOptions,
        onExportComplete: () -> Unit,
    ) {
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(uri)?.use { outputStream ->
                val csvData = generateCsvData(favorites, options)
                outputStream.write(csvData.toByteArray())
            }
            onExportComplete()
        }
    }

    // SY -->

    /**
     * Reading history as CSV: one row per read chapter, newest data as
     * stored (read_at is an ISO-8601 instant, duration in seconds).
     */
    suspend fun exportHistoryToCsv(
        context: Context,
        uri: Uri,
        history: List<HistoryWithRelations>,
        onExportComplete: () -> Unit,
    ) {
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(uri)?.use { outputStream ->
                val rows = buildList(history.size + 1) {
                    add(listOf("manga_title", "chapter_number", "read_at", "read_duration_seconds"))
                    history.forEach { entry ->
                        add(
                            listOf(
                                entry.userTitle ?: entry.ogTitle,
                                entry.chapterNumber.toString(),
                                entry.readAt?.toString() ?: "",
                                (entry.readDuration / 1000).toString(),
                            ),
                        )
                    }
                }
                outputStream.write(rowsToCsv(rows).toByteArray())
            }
            onExportComplete()
        }
    }
    // SY <--

    private val escapeRequired = listOf("\r", "\n", "\"", ",")

    private fun generateCsvData(favorites: List<Manga>, options: ExportOptions): String {
        val columnSize = listOf(
            options.includeTitle,
            options.includeAuthor,
            options.includeArtist,
        )
            .count { it }

        val rows = buildList(favorites.size) {
            favorites.forEach { manga ->
                buildList(columnSize) {
                    if (options.includeTitle) add(manga.title)
                    if (options.includeAuthor) add(manga.author)
                    if (options.includeArtist) add(manga.artist)
                }
                    .let(::add)
            }
        }
        return rowsToCsv(rows)
    }

    private fun rowsToCsv(rows: List<List<String?>>): String {
        return rows.joinToString("\r\n") { columns ->
            columns.joinToString(",") columns@{ column ->
                if (column.isNullOrBlank()) return@columns ""
                if (escapeRequired.any { column.contains(it) }) {
                    column.replace("\"", "\"\"").let { "\"$it\"" }
                } else {
                    column
                }
            }
        }
    }
}
