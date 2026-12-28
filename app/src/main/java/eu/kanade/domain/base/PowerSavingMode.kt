package eu.kanade.domain.base

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences

/**
 * SY-specific file
 *
 * One-button power-saving profile. Switching it on snapshots the settings
 * it touches, then applies the frugal values; switching it off restores
 * the snapshot exactly, so nothing the user had chosen is lost. Settings
 * changed by hand while the mode is on are overwritten by the restore.
 */
object PowerSavingMode {

    fun setEnabled(
        enabled: Boolean,
        base: BasePreferences,
        source: SourcePreferences,
        library: LibraryPreferences,
        download: DownloadPreferences,
        ui: UiPreferences,
    ) {
        if (enabled == base.powerSavingMode.get()) return
        if (enabled) {
            base.powerSavingSnapshot.set(
                listOf(
                    base.batterySaverUpdates.get(),
                    base.updatesUnmeteredOnly.get(),
                    base.autoCheckAppUpdate.get(),
                    base.highQualityRenderer.get(),
                    source.autoUpdateExtensions.get(),
                    library.autoUpdateInterval.get(),
                    library.autoUpdateDeviceRestrictions.get().joinToString(","),
                    download.downloadOnlyOverWifi.get(),
                    download.parallelSourceLimit.get(),
                    download.parallelPageLimit.get(),
                    download.autoDownloadWhileReading.get(),
                    download.downloadNewChapters.get(),
                    ui.imagesInDescription.get(),
                ).joinToString(";"),
            )
            base.batterySaverUpdates.set(true)
            base.updatesUnmeteredOnly.set(true)
            base.autoCheckAppUpdate.set(false)
            base.highQualityRenderer.set(false)
            source.autoUpdateExtensions.set(false)
            val interval = library.autoUpdateInterval.get()
            if (interval in 1 until 24) library.autoUpdateInterval.set(24)
            library.autoUpdateDeviceRestrictions.set(
                library.autoUpdateDeviceRestrictions.get() +
                    LibraryPreferences.DEVICE_ONLY_ON_WIFI +
                    LibraryPreferences.DEVICE_CHARGING,
            )
            download.downloadOnlyOverWifi.set(true)
            download.parallelSourceLimit.set(minOf(download.parallelSourceLimit.get(), 2))
            download.parallelPageLimit.set(minOf(download.parallelPageLimit.get(), 2))
            download.autoDownloadWhileReading.set(0)
            download.downloadNewChapters.set(false)
            ui.imagesInDescription.set(false)
        } else {
            val parts = base.powerSavingSnapshot.get().split(";")
            if (parts.size == 13) {
                base.batterySaverUpdates.set(parts[0].toBoolean())
                base.updatesUnmeteredOnly.set(parts[1].toBoolean())
                base.autoCheckAppUpdate.set(parts[2].toBoolean())
                base.highQualityRenderer.set(parts[3].toBoolean())
                source.autoUpdateExtensions.set(parts[4].toBoolean())
                parts[5].toIntOrNull()?.let { library.autoUpdateInterval.set(it) }
                library.autoUpdateDeviceRestrictions.set(
                    parts[6].split(",").filter { it.isNotEmpty() }.toSet(),
                )
                download.downloadOnlyOverWifi.set(parts[7].toBoolean())
                parts[8].toIntOrNull()?.let { download.parallelSourceLimit.set(it) }
                parts[9].toIntOrNull()?.let { download.parallelPageLimit.set(it) }
                parts[10].toIntOrNull()?.let { download.autoDownloadWhileReading.set(it) }
                download.downloadNewChapters.set(parts[11].toBoolean())
                ui.imagesInDescription.set(parts[12].toBoolean())
            }
            base.powerSavingSnapshot.set("")
        }
        base.powerSavingMode.set(enabled)
    }
}
