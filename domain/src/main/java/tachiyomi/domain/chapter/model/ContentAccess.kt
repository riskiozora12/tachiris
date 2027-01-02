package tachiyomi.domain.chapter.model

import tachiyomi.core.common.util.system.RustWave5
import kotlin.time.Instant

sealed interface ContentAccess {
    data object Open : ContentAccess
    data object Unlocked : ContentAccess
    data object Locked : ContentAccess
    data class Scheduled(val unlockAt: Instant) : ContentAccess

    val code: Int
        // SY -->
        get() = RustWave5.contentAccessCode(
            when (this) {
                Open -> "Open"
                Unlocked -> "Unlocked"
                Locked -> "Locked"
                is Scheduled -> "Scheduled"
            },
        ) ?: when (this) {
            // SY <--
            Open -> 0
            Unlocked -> 1
            Locked -> 2
            is Scheduled -> 3
        }

    companion object {
        /** The access stored as [code], [Locked] for anything that can't be read back, so it's never shown as open. */
        fun of(code: Int, unlockAt: Instant?): ContentAccess =
            // SY -->
            RustWave5.contentAccessOf(code, unlockAt != null)?.let { name ->
                return when (name) {
                    "Open" -> Open
                    "Unlocked" -> Unlocked
                    "Scheduled" -> unlockAt?.let(::Scheduled) ?: Locked
                    else -> Locked
                }
            } ?: when (code) {
                // SY <--
                0 -> Open
                1 -> Unlocked
                3 -> unlockAt?.let(::Scheduled) ?: Locked
                else -> Locked
            }
    }
}
