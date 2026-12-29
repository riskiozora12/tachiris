package eu.kanade.domain.source.interactor

import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference

/**
 * SY-specific file
 */
class GetIncognitoStateTest {

    private fun state(global: Boolean, incognitoPackages: Set<String>): GetIncognitoState {
        val basePreferences = mockk<BasePreferences> {
            every { incognitoMode } returns mockk<Preference<Boolean>> {
                every { get() } returns global
            }
        }
        val sourcePreferences = mockk<SourcePreferences> {
            every { incognitoExtensions } returns mockk<Preference<Set<String>>> {
                every { get() } returns incognitoPackages
            }
        }
        val extensionManager = mockk<ExtensionManager> {
            coEvery { getExtensionPackage(10L) } returns "pkg.incognito"
            coEvery { getExtensionPackage(20L) } returns "pkg.normal"
            coEvery { getExtensionPackage(6969L) } returns null
        }
        return GetIncognitoState(basePreferences, sourcePreferences, extensionManager)
    }

    @Test
    fun `merged constituents are checked by their own source`() = runTest {
        val incognito = state(global = false, incognitoPackages = setOf("pkg.incognito"))
            .awaitIncognitoSources(listOf(6969L, 10L, 20L))

        assertEquals(setOf(10L), incognito)
    }

    @Test
    fun `global incognito covers every constituent`() = runTest {
        val incognito = state(global = true, incognitoPackages = emptySet())
            .awaitIncognitoSources(listOf(6969L, 10L, 20L))

        assertEquals(setOf(6969L, 10L, 20L), incognito)
    }

    @Test
    fun `no incognito extension means no incognito source`() = runTest {
        val incognito = state(global = false, incognitoPackages = emptySet())
            .awaitIncognitoSources(listOf(10L, 20L))

        assertEquals(emptySet<Long>(), incognito)
    }
}
