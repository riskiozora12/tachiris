package eu.kanade.tachiyomi.source

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceScreen
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

interface ConfigurableSource : Source {

    /**
     * Gets instance of [SharedPreferences] scoped to the specific source.
     *
     * @since extensions-lib 1.5
     */
    fun getSourcePreferences(): SharedPreferences =
        Injekt.get<Context>().getSharedPreferences(preferenceKey(), Context.MODE_PRIVATE)

    fun setupPreferenceScreen(screen: PreferenceScreen)
}

fun ConfigurableSource.preferenceKey(): String = "source_$id"

/**
 * The source's preferences, honoring a [ConfigurableSource.getSourcePreferences]
 * override. Extensions compiled against an older lib may not have the method
 * at all; those fall back to the default `source_$id` file (API5-01).
 */
fun ConfigurableSource.sourcePreferences(): SharedPreferences =
    try {
        getSourcePreferences()
    } catch (_: Throwable) {
        Injekt.get<Context>().getSharedPreferences(preferenceKey(), Context.MODE_PRIVATE)
    }

fun sourcePreferences(key: String): SharedPreferences =
    Injekt.get<Context>().getSharedPreferences(key, Context.MODE_PRIVATE)
