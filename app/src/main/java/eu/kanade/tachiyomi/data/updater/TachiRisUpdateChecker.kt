package eu.kanade.tachiyomi.data.updater

import android.os.Build
import dev.zacsweers.metro.Inject
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat

/**
 * SY-specific file
 *
 * Checks our own GitHub release for a newer TachiRust. The release tag is
 * fixed, so the version is read from the release name/body marker
 * ("TachiRust x.y.z", formerly "TachiRis x.y.z") that publishing writes
 * there, and compared against
 * [BuildConfig.VERSION_NAME]. The asset matching this device's ABI is
 * picked for download. Checks are throttled to once per
 * [CHECK_INTERVAL_MS] (unauthenticated GitHub API rate limit) and any
 * network failure is silent.
 */
@Inject
class TachiRisUpdateChecker(
    private val network: NetworkHelper,
    private val preferences: BasePreferences,
) {

    data class Update(
        val version: String,
        val info: String,
        val releaseLink: String,
        val downloadLink: String,
    )

    /**
     * The outcome of a check. [Failed] is kept apart from [NoUpdate]: a
     * network or server failure must never be reported to the user as
     * "no new updates available".
     */
    sealed interface Result {
        data class Available(val update: Update) : Result
        data object NoUpdate : Result
        data object Failed : Result

        /** Skipped because the previous successful check is still fresh. */
        data object Throttled : Result
    }

    /** Returns the update when a newer version exists, else null. */
    suspend fun check(force: Boolean = false): Update? {
        return (checkWithResult(force) as? Result.Available)?.update
    }

    suspend fun checkWithResult(force: Boolean = false): Result {
        val now = System.currentTimeMillis()
        // Battery-saving mode checks at most once a day instead of every
        // few hours; it is off by default.
        val intervalMs = if (preferences.batterySaverUpdates.get()) {
            BATTERY_SAVER_CHECK_INTERVAL_MS
        } else {
            CHECK_INTERVAL_MS
        }
        if (!force && now - preferences.lastAppUpdateCheck.get() < intervalMs) {
            return Result.Throttled
        }
        return withContext(Dispatchers.IO) {
            try {
                val body = network.client.newCall(GET(RELEASE_API_URL)).await().use { response ->
                    if (!response.isSuccessful) return@withContext Result.Failed
                    response.body.string()
                }
                val result = parse(body)
                // The throttle is only spent on a successful check, so a
                // failed attempt (offline, rate-limited, server error, an
                // unreadable release) can be retried straight away instead
                // of being silenced for the whole interval.
                if (result != Result.Failed) {
                    preferences.lastAppUpdateCheck.set(now)
                }
                result
            } catch (e: Exception) {
                logcat(LogPriority.INFO, e) { "TachiRust update check failed" }
                Result.Failed
            }
        }
    }

    private fun parse(body: String): Result {
        val release = JSONObject(body)
        // A release we cannot read a version from, or that has no APK for
        // this device, is a failed check, not proof that no update exists.
        val marker = VERSION_REGEX.find(release.optText("name"))
            ?: VERSION_REGEX.find(release.optText("body"))
            ?: return Result.Failed
        val version = marker.groupValues[1]
        if (!isNewer(version, BuildConfig.VERSION_NAME)) return Result.NoUpdate

        // Accept the renamed asset first, then the pre-rename name, so a
        // release published with either naming still offers a download.
        val wantedAssets = if (Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }) {
            listOf("tachirust.apk", "tachiris.apk")
        } else {
            listOf("tachirust-arm32.apk", "tachiris-arm32.apk")
        }
        val assets = release.optJSONArray("assets") ?: return Result.Failed
        var downloadLink: String? = null
        for (wantedAsset in wantedAssets) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (asset.optText("name") == wantedAsset) {
                    downloadLink = asset.optText("browser_download_url")
                    break
                }
            }
            if (!downloadLink.isNullOrBlank()) break
        }
        if (downloadLink.isNullOrBlank()) return Result.Failed

        return Result.Available(
            Update(
                version = version,
                info = release.optText("body"),
                releaseLink = release.optText("html_url", REPO_URL),
                downloadLink = downloadLink,
            ),
        )
    }

    private fun isNewer(candidate: String, current: String): Boolean {
        val newParts = candidate.split(".").map { it.toIntOrNull() ?: 0 }
        val oldParts = current.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(newParts.size, oldParts.size)) {
            val newPart = newParts.getOrElse(i) { 0 }
            val oldPart = oldParts.getOrElse(i) { 0 }
            if (newPart != oldPart) return newPart > oldPart
        }
        return false
    }

    companion object {
        const val REPO_URL = "https://github.com/riskiozora12/tachiris"
        private const val RELEASE_API_URL =
            "https://api.github.com/repos/riskiozora12/tachiris/releases/latest"
        private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
        private const val BATTERY_SAVER_CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
        // Both names: releases up to 1.1.0 say "TachiRis x.y.z", newer
        // ones say "TachiRust x.y.z"; either marker must be recognised.
        private val VERSION_REGEX = Regex("""Tachi(?:Ris|Rust)\s+v?(\d+\.\d+\.\d+)""")
    }
}

// SY -->
/**
 * optString that treats an explicit JSON null as missing. On Android 11
 * org.json returns the text "null" for an explicit null instead of the
 * fallback, which would otherwise pass blank checks as a real value.
 */
private fun org.json.JSONObject.optText(name: String, fallback: String = ""): String {
    return if (isNull(name)) fallback else optString(name, fallback)
}
// SY <--
