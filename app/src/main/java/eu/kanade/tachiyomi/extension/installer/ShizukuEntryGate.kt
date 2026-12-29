package eu.kanade.tachiyomi.extension.installer

/**
 * SY-specific file
 *
 * Decides what happens to a queued Shizuku install entry. Without a live
 * shell interface the entry must go to the system installer; processing it
 * anyway deleted the APK without installing and stalled the queue
 * (NTF3-01).
 */
internal object ShizukuEntryGate {

    enum class Action {
        INSTALL_VIA_SHIZUKU,
        FALLBACK_TO_SYSTEM_INSTALLER,
    }

    fun decide(shellAvailable: Boolean): Action =
        if (shellAvailable) {
            Action.INSTALL_VIA_SHIZUKU
        } else {
            Action.FALLBACK_TO_SYSTEM_INSTALLER
        }
}
