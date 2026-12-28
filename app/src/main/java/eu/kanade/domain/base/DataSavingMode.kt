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
            base.dataSavingSnapshot.set(
                listOf(
                    source.dataSaver.get().name,
                    source.dataSaverImageQuality.get(),
                    source.dataSaverIgnoreJpeg.get(),
                    source.dataSaverIgnoreGif.get(),
                    source.dataSaverImageFormatJpeg.get(),
                    source.dataSaverDownloader.get(),
                    base.updatesUnmeteredOnly.get(),
                    base.autoCheckAppUpdate.get(),
                    source.autoUpdateExtensions.get(),
                    library.autoUpdateDeviceRestrictions.get().joinToString(","),
                    download.downloadOnlyOverWifi.get(),
                    download.autoDownloadWhileReading.get(),
                    download.downloadNewChapters.get(),
                    ui.imagesInDescription.get(),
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
            base.dataSavingSnapshot.set("")
        }
        base.dataSavingMode.set(enabled)
    }
}
