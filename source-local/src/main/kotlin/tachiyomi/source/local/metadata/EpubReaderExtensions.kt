package tachiyomi.source.local.metadata

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import mihon.core.archive.EpubReader
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Fills manga and chapter metadata using this epub file's metadata.
 */
fun EpubReader.fillMetadata(manga: SManga, chapter: SChapter) {
    val ref = getPackageHref()
    val doc = getPackageDocument(ref)

    val title = doc.getElementsByTag("dc:title").first()
    val creator = doc.getElementsByTag("dc:creator").first()
    val description = doc.getElementsByTag("dc:description").first()
    var date = doc.getElementsByTag("dc:date").first()
    if (date == null) {
        date = doc.select("meta[property=dcterms:modified]").first()
    }

    val creators = doc.getElementsByTag("dc:creator").eachText().filter { it.isNotBlank() }
    if (creators.isNotEmpty()) manga.author = creators.joinToString(", ")
    description?.text()?.let { manga.description = it }
    doc.getElementsByTag("dc:subject").eachText().filter { it.isNotBlank() }
        .takeIf { it.isNotEmpty() }
        ?.let { manga.genre = it.joinToString(", ") }
    doc.getElementsByTag("dc:language").first()?.text()?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { manga.language = it }

    title?.text()?.let { chapter.name = it }

    doc.getElementsByTag("dc:publisher").eachText()
        .ifEmpty { listOfNotNull(creator?.text()) }
        .takeIf { it.isNotEmpty() }
        ?.let { chapter.scanlators = it }

    if (date != null) {
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ssZ",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd",
            "yyyy-MM",
            "yyyy",
        )
        for (pattern in patterns) {
            try {
                val parsedDate = SimpleDateFormat(pattern, Locale.getDefault()).parse(date.text().trim())
                if (parsedDate != null) {
                    chapter.date_upload = parsedDate.time
                    break
                }
            } catch (e: ParseException) {
                // Try next pattern
            }
        }
    }
}
