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

    /** Returns the update when a newer version exists, else null. */
    suspend fun check(force: Boolean = false): Update? {
        val now = System.currentTimeMillis()
        if (!force && now - preferences.lastAppUpdateCheck.get() < CHECK_INTERVAL_MS) {
            return null
        }
        preferences.lastAppUpdateCheck.set(now)
        return withContext(Dispatchers.IO) {
            try {
                val body = network.client.newCall(GET(RELEASE_API_URL)).await().use { response ->
                    if (!response.isSuccessful) return@withContext null
                    response.body.string()
                }
                parse(body)
            } catch (e: Exception) {
                logcat(LogPriority.INFO, e) { "TachiRust update check failed" }
                null
            }
        }
    }

    private fun parse(body: String): Update? {
        val release = JSONObject(body)
        val marker = VERSION_REGEX.find(release.optString("name"))
            ?: VERSION_REGEX.find(release.optString("body"))
            ?: return null
        val version = marker.groupValues[1]
        if (!isNewer(version, BuildConfig.VERSION_NAME)) return null

        // Accept the renamed asset first, then the pre-rename name, so a
        // release published with either naming still offers a download.
        val wantedAssets = if (Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }) {
            listOf("tachirust.apk", "tachiris.apk")
        } else {
            listOf("tachirust-arm32.apk", "tachiris-arm32.apk")
        }
        val assets = release.optJSONArray("assets") ?: return null
        var downloadLink: String? = null
        for (wantedAsset in wantedAssets) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (asset.optString("name") == wantedAsset) {
                    downloadLink = asset.optString("browser_download_url")
                    break
                }
            }
            if (!downloadLink.isNullOrBlank()) break
        }
        if (downloadLink.isNullOrBlank()) return null

        return Update(
            version = version,
            info = release.optString("body"),
            releaseLink = release.optString("html_url", REPO_URL),
            downloadLink = downloadLink,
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
        // Both names: releases up to 1.1.0 say "TachiRis x.y.z", newer
        // ones say "TachiRust x.y.z"; either marker must be recognised.
        private val VERSION_REGEX = Regex("""Tachi(?:Ris|Rust)\s+v?(\d+\.\d+\.\d+)""")
    }
}
