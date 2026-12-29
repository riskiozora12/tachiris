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
                outputStream.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                outputStream.write(csvData.toByteArray(Charsets.UTF_8))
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
                    add(
                        listOf(
                            "manga_title",
                            "chapter_number",
                            "read_at",
                            "read_duration_seconds",
                            "manga_id",
                            "chapter_id",
                        ),
                    )
                    history.forEach { entry ->
                        add(
                            listOf(
                                entry.userTitle ?: entry.ogTitle,
                                // S18-02: no -1.0/NaN sentinel, keep ms precision.
                                entry.chapterNumber.takeIf { it > -1 && !it.isNaN() }?.toString() ?: "",
                                entry.readAt?.toString() ?: "",
                                (entry.readDuration / 1000.0).toString(),
                            ),
                        )
                    }
                }
                outputStream.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                outputStream.write(rowsToCsv(rows).toByteArray(Charsets.UTF_8))
            }
            onExportComplete()
        }
    }
    // SY <--

    private val escapeRequired = listOf("\r", "\n", "\"", ",")

    internal fun generateCsvData(favorites: List<Manga>, options: ExportOptions): String {
        // No columns selected is not an export; the dialog disables Save
        // too, this keeps the exporter honest for any other caller.
        require(options.includeTitle || options.includeAuthor || options.includeArtist) {
            "Select at least one column to export"
        }
        val header = buildList {
            if (options.includeTitle) add("title")
            if (options.includeAuthor) add("author")
            if (options.includeArtist) add("artist")
            // Identity columns always ride along so rows from different
            // sources with the same title stay distinguishable.
            add("source_id")
            add("url")
        }
        // Deterministic order: the favorites query has no ORDER BY, so
        // sort here instead of exporting physical row order.
        val sorted = favorites.sortedWith(
            compareBy<Manga> { it.title.lowercase() }.thenBy { it.source }.thenBy { it.url },
        )
        val rows = buildList(sorted.size + 1) {
            add(header)
            sorted.forEach { manga ->
                buildList {
                    if (options.includeTitle) add(manga.title)
                    if (options.includeAuthor) add(manga.author)
                    if (options.includeArtist) add(manga.artist)
                    add(manga.source.toString())
                    add(manga.url)
                }
                    .let(::add)
            }
        }
        return rowsToCsv(rows)
    }

    private fun rowsToCsv(rows: List<List<String?>>): String {
        return rows.joinToString("\r\n") { columns ->
            columns.joinToString(",") columns@{ column ->
                if (column == null) return@columns ""
                // S18-02: whitespace-only cells are data; quote them.
                if (column.isBlank() || escapeRequired.any { column.contains(it) }) {
                    column.replace("\"", "\"\"").let { "\"$it\"" }
                } else {
                    column
                }
            }
        }
    }
}
