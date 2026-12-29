package eu.kanade.domain.base

import android.content.Context
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences

/**
 * SY-specific file
 */
class SaverModeOverlapTest {

    private class Fixture {
        val store = InMemoryPreferenceStore()
        val base = BasePreferences(mockk<Context>(relaxed = true), store)
        val source = SourcePreferences(store)
        val library = LibraryPreferences(store)
        val download = DownloadPreferences(store)
        val ui = UiPreferences(store)

        fun power(enabled: Boolean) =
            PowerSavingMode.setEnabled(enabled, base, source, library, download, ui)

        fun data(enabled: Boolean) =
            DataSavingMode.setEnabled(enabled, base, source, library, download, ui)

        /** Non-frugal user choices, distinct from both modes' frugal values. */
        fun seedUserChoices() {
            base.updatesUnmeteredOnly.set(false)
            base.autoCheckAppUpdate.set(true)
            source.autoUpdateExtensions.set(true)
            library.autoUpdateDeviceRestrictions.set(emptySet())
            download.downloadOnlyOverWifi.set(false)
            download.autoDownloadWhileReading.set(3)
            download.downloadNewChapters.set(true)
            ui.imagesInDescription.set(true)
            // Mode-unique choices.
            base.highQualityRenderer.set(true)
            library.autoUpdateInterval.set(6)
            download.parallelSourceLimit.set(5)
            source.dataSaverImageQuality.set(90)
        }

        fun assertUserChoicesRestored() {
            assertFalse(base.updatesUnmeteredOnly.get())
            assertTrue(base.autoCheckAppUpdate.get())
            assertTrue(source.autoUpdateExtensions.get())
            assertEquals(emptySet<String>(), library.autoUpdateDeviceRestrictions.get())
            assertFalse(download.downloadOnlyOverWifi.get())
            assertEquals(3, download.autoDownloadWhileReading.get())
            assertTrue(download.downloadNewChapters.get())
            assertTrue(ui.imagesInDescription.get())
            assertTrue(base.highQualityRenderer.get())
            assertEquals(6, library.autoUpdateInterval.get())
            assertEquals(5, download.parallelSourceLimit.get())
            assertEquals(90, source.dataSaverImageQuality.get())
            assertEquals(SourcePreferences.DataSaver.NONE, source.dataSaver.get())
        }

        fun assertSharedFrugal() {
            assertTrue(base.updatesUnmeteredOnly.get())
            assertFalse(base.autoCheckAppUpdate.get())
            assertFalse(source.autoUpdateExtensions.get())
            assertTrue(download.downloadOnlyOverWifi.get())
            assertEquals(0, download.autoDownloadWhileReading.get())
            assertFalse(download.downloadNewChapters.get())
            assertFalse(ui.imagesInDescription.get())
        }
    }

    @Test
    fun `power then data, off in same order, restores user choices`() {
        val f = Fixture()
        f.seedUserChoices()

        f.power(true)
        f.data(true)
        f.assertSharedFrugal()

        f.power(false)
        // Data-saving is still on: shared settings must stay frugal, and
        // power-only settings come back.
        f.assertSharedFrugal()
        assertTrue(f.base.highQualityRenderer.get())
        assertEquals(
            setOf(
                LibraryPreferences.DEVICE_ONLY_ON_WIFI,
                LibraryPreferences.DEVICE_NETWORK_NOT_METERED,
            ),
            f.library.autoUpdateDeviceRestrictions.get(),
        )

        f.data(false)
        f.assertUserChoicesRestored()
    }

    @Test
    fun `data then power, off in reverse order, restores user choices`() {
        val f = Fixture()
        f.seedUserChoices()

        f.data(true)
        f.power(true)
        f.assertSharedFrugal()

        f.power(false)
        f.assertSharedFrugal()
        f.data(false)
        f.assertUserChoicesRestored()
    }

    @Test
    fun `single mode on and off still restores exactly`() {
        val f = Fixture()
        f.seedUserChoices()

        f.power(true)
        f.assertSharedFrugal()
        f.power(false)
        f.assertUserChoicesRestored()

        f.data(true)
        f.assertSharedFrugal()
        f.data(false)
        f.assertUserChoicesRestored()
    }
}
