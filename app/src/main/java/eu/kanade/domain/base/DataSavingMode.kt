package eu.kanade.domain.base

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences

/**
 * SY-specific file
 *
 * One-button data-saving profile, same snapshot/restore contract as
 * [PowerSavingMode]: switching it off puts back exactly what was there
 * before it was switched on.
 */
object DataSavingMode {

    fun setEnabled(
        enabled: Boolean,
        base: BasePreferences,
        source: SourcePreferences,
        library: LibraryPreferences,
        download: DownloadPreferences,
        ui: UiPreferences,
    ) {
        if (enabled == base.dataSavingMode.get()) return
        if (enabled) {
            // Shared settings inherit the originals from the power-saving
            // snapshot when that mode is already on; see PowerSavingMode.
            val powerParts = if (base.powerSavingMode.get()) {
                base.powerSavingSnapshot.get().split(";").takeIf { it.size == 13 }
            } else {
                null
            }
            base.dataSavingSnapshot.set(
                listOf(
                    source.dataSaver.get().name,
                    source.dataSaverImageQuality.get(),
                    source.dataSaverIgnoreJpeg.get(),
                    source.dataSaverIgnoreGif.get(),
                    source.dataSaverImageFormatJpeg.get(),
                    source.dataSaverDownloader.get(),
                    powerParts?.get(1) ?: base.updatesUnmeteredOnly.get(),
                    powerParts?.get(2) ?: base.autoCheckAppUpdate.get(),
                    powerParts?.get(4) ?: source.autoUpdateExtensions.get(),
                    powerParts?.get(6) ?: library.autoUpdateDeviceRestrictions.get().joinToString(","),
                    powerParts?.get(7) ?: download.downloadOnlyOverWifi.get(),
                    powerParts?.get(10) ?: download.autoDownloadWhileReading.get(),
                    powerParts?.get(11) ?: download.downloadNewChapters.get(),
                    powerParts?.get(12) ?: ui.imagesInDescription.get(),
                ).joinToString(";"),
            )
            // wsrv.nl needs no server of the user's own, unlike the others.
            if (source.dataSaver.get() == SourcePreferences.DataSaver.NONE) {
                source.dataSaver.set(SourcePreferences.DataSaver.WSRV_NL)
            }
            source.dataSaverImageQuality.set(minOf(source.dataSaverImageQuality.get(), 50))
            source.dataSaverIgnoreJpeg.set(false)
            source.dataSaverIgnoreGif.set(false)
            source.dataSaverImageFormatJpeg.set(true)
            source.dataSaverDownloader.set(true)
            base.updatesUnmeteredOnly.set(true)
            base.autoCheckAppUpdate.set(false)
            source.autoUpdateExtensions.set(false)
            library.autoUpdateDeviceRestrictions.set(
                library.autoUpdateDeviceRestrictions.get() +
                    LibraryPreferences.DEVICE_ONLY_ON_WIFI +
                    LibraryPreferences.DEVICE_NETWORK_NOT_METERED,
            )
            download.downloadOnlyOverWifi.set(true)
            download.autoDownloadWhileReading.set(0)
            download.downloadNewChapters.set(false)
            ui.imagesInDescription.set(false)
        } else {
            val parts = base.dataSavingSnapshot.get().split(";")
            if (parts.size == 14) {
                runCatching { SourcePreferences.DataSaver.valueOf(parts[0]) }
                    .getOrNull()?.let { source.dataSaver.set(it) }
                parts[1].toIntOrNull()?.let { source.dataSaverImageQuality.set(it) }
                source.dataSaverIgnoreJpeg.set(parts[2].toBoolean())
                source.dataSaverIgnoreGif.set(parts[3].toBoolean())
                source.dataSaverImageFormatJpeg.set(parts[4].toBoolean())
                source.dataSaverDownloader.set(parts[5].toBoolean())
                if (base.powerSavingMode.get()) {
                    // Shared settings stay at power-saving's frugal values;
                    // only this mode's device restrictions come off.
                    library.autoUpdateDeviceRestrictions.set(
                        parts[9].split(",").filter { it.isNotEmpty() }.toSet() +
                            LibraryPreferences.DEVICE_ONLY_ON_WIFI +
                            LibraryPreferences.DEVICE_CHARGING,
                    )
                } else {
                    base.updatesUnmeteredOnly.set(parts[6].toBoolean())
                    base.autoCheckAppUpdate.set(parts[7].toBoolean())
                    source.autoUpdateExtensions.set(parts[8].toBoolean())
                    library.autoUpdateDeviceRestrictions.set(
                        parts[9].split(",").filter { it.isNotEmpty() }.toSet(),
                    )
                    download.downloadOnlyOverWifi.set(parts[10].toBoolean())
                    parts[11].toIntOrNull()?.let { download.autoDownloadWhileReading.set(it) }
                    download.downloadNewChapters.set(parts[12].toBoolean())
                    ui.imagesInDescription.set(parts[13].toBoolean())
                }
            }
            base.dataSavingSnapshot.set("")
        }
        base.dataSavingMode.set(enabled)
    }
}
