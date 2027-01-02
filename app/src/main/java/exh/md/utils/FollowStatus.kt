package exh.md.utils

import tachiyomi.core.common.util.system.RustWave3
import java.util.Locale

/**
 * SY-specific file
 */
enum class FollowStatus(val long: Long) {
    UNFOLLOWED(0L),
    READING(1L),
    COMPLETED(2L),
    ON_HOLD(3L),
    PLAN_TO_READ(4L),
    DROPPED(5L),
    RE_READING(6L),
    ;

    fun toDex(): String = RustWave3.followStatusToDex(this.name) ?: this.name.lowercase(Locale.US)

    companion object {
        fun fromDex(
            value: String?,
        ): FollowStatus = RustWave3.followStatusFromDex(value)
            ?.let { name -> entries.firstOrNull { it.name == name } }
            ?: entries.firstOrNull { it.name.lowercase(Locale.US) == value } ?: UNFOLLOWED
        fun fromLong(value: Long): FollowStatus = RustWave3.followStatusFromLong(value)
            ?.let { name -> entries.firstOrNull { it.name == name } }
            ?: entries.firstOrNull { it.long == value } ?: UNFOLLOWED
    }
}
