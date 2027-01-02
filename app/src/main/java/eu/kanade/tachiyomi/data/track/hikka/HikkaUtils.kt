package eu.kanade.tachiyomi.data.track.hikka

import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.hikka.dto.HKAuthor
import tachiyomi.core.common.util.system.RustWave4
import java.util.UUID

internal fun Track.toApiStatus(): String {
    // SY -->
    RustWave4.hikkaToApiStatus(status)?.let { return it }
    // SY <--
    return when (status) {
        Hikka.READING -> "reading"
        Hikka.COMPLETED -> "completed"
        Hikka.ON_HOLD -> "on_hold"
        Hikka.DROPPED -> "dropped"
        Hikka.PLAN_TO_READ -> "planned"
        Hikka.REREADING -> "reading"
        else -> throw NotImplementedError("Hikka: Unknown status: $status")
    }
}

internal fun toTrackStatus(status: String): Long {
    // SY -->
    RustWave4.hikkaFromApiStatus(status)?.let { return it }
    // SY <--
    return when (status) {
        "reading" -> Hikka.READING
        "completed" -> Hikka.COMPLETED
        "on_hold" -> Hikka.ON_HOLD
        "dropped" -> Hikka.DROPPED
        "planned" -> Hikka.PLAN_TO_READ
        else -> throw NotImplementedError("Hikka: Unknown status: $status")
    }
}

internal fun stringToNumber(input: String): Long {
    val uuid = UUID.nameUUIDFromBytes(input.toByteArray())
    return uuid.mostSignificantBits and Long.MAX_VALUE
}

// SY ->
fun List<HKAuthor>.getNamesByRole(roleSlug: String): String =
    this.filter { author -> author.roles.any { role -> role.slug == roleSlug } }
        .mapNotNull { author -> with(author.person) { nameUa ?: nameEn ?: nameNative } }
        .joinToString(separator = ", ")
// <- SY
