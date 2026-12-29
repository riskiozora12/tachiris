package tachiyomi.core.metadata.tachiyomi

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

@Serializable
class MangaDetails(
    val title: String? = null,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    val genre: List<String>? = null,
    val status: Int? = null,
)

// SY -->
private val legacyMangaDetailsFields = setOf("title", "author", "artist", "description", "genre", "status")

/**
 * Parses [text] only when it really is the old Tachiyomi details format: a JSON
 * object holding nothing but the known fields, with at least one of them set.
 * Any other JSON file in a local manga folder belongs to something else and
 * must be left alone, so it returns null instead of an all-null details.
 */
fun parseLegacyMangaDetails(text: String): MangaDetails? {
    val element = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
    if (element.keys.isEmpty() || !legacyMangaDetailsFields.containsAll(element.keys)) return null
    if (element.values.all { it is JsonNull }) return null
    return runCatching { Json.decodeFromJsonElement(MangaDetails.serializer(), element) }.getOrNull()
}
// SY <--
