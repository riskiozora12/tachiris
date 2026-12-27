package eu.kanade.tachiyomi.network

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.util.system.WebViewUtil
import mihon.core.metro.IsDebugBuild
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

@Inject
@SingleIn(AppScope::class)
class NetworkPreferences(
    preferenceStore: PreferenceStore,
    @IsDebugBuild isDebugBuild: Boolean,
) {

    val redactSensitiveHeaders: Preference<Boolean> = preferenceStore.getBoolean(
        "redact_sensitive_headers",
        true,
    )

    val verboseLogging: Preference<Boolean> = preferenceStore.getBoolean(
        "verbose_logging",
        isDebugBuild,
    )

    // SY -->
    // Cloudflare DoH on by default. The default only applies while the key
    // is absent (fresh install / never touched); a provider the user picked
    // explicitly, including "Disabled" (-1), is stored and keeps winning.
    val dohProvider: Preference<Int> = preferenceStore.getInt("doh_provider", PREF_DOH_CLOUDFLARE)
    // SY <--

    val defaultUserAgent: Preference<String> = preferenceStore.getString(
        "default_user_agent",
        WebViewUtil.getDefaultUserAgent(),
    )
}
