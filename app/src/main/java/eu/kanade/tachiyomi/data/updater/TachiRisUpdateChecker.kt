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
        // SY -->
        /** GitHub asset digest ("sha256:<hex>"), when the API provides one. */
        val downloadDigest: String? = null,
        /** GitHub asset size in bytes, 0 when unknown. */
        val downloadSize: Long = 0,
        // SY <--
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
        val lastCheck = preferences.lastAppUpdateCheck.get()
        if (!force && lastCheck in 1..now && now - lastCheck < intervalMs) {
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
        // U3: take the highest marker, not the first: a changelog that
        // mentions the previous version ("naik dari TachiRust 2.0.0")
        // before the new one must not hide the update.
        val version = listOf(release.optText("name"), release.optText("body"))
            .firstNotNullOfOrNull { text ->
                VERSION_REGEX.findAll(text).map { it.groupValues[1] }
                    .maxWithOrNull { a, b -> compareVersions(a, b) }
            }
            ?: return Result.Failed
        if (!isNewer(version, BuildConfig.VERSION_NAME)) return Result.NoUpdate

        // Accept the renamed asset first, then the pre-rename name, so a
        // release published with either naming still offers a download.
        // U2: the primary ABI decides; an arm64 phone running the 32-bit
        // build, or an x86 device, must not be offered an APK that can
        // never install over the current one.
        val wantedAssets = when (Build.SUPPORTED_ABIS.firstOrNull()) {
            "arm64-v8a" -> listOf("tachirust.apk", "tachiris.apk")
            "armeabi-v7a" -> listOf("tachirust-arm32.apk", "tachiris-arm32.apk")
            else -> return Result.Failed
        }
        val assets = release.optJSONArray("assets") ?: return Result.Failed
        var downloadLink: String? = null
        var downloadDigest: String? = null
        var downloadSize = 0L
        for (wantedAsset in wantedAssets) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (asset.optText("name") == wantedAsset) {
                    downloadLink = asset.optText("browser_download_url")
                    downloadDigest = asset.optText("digest").ifBlank { null }
                    downloadSize = asset.optLong("size", 0)
                    break
                }
            }
            if (!downloadLink.isNullOrBlank()) break
        }
        // U1: the download URL is bound to our own GitHub release over
        // https before it is ever offered; a tampered/MITM release JSON
        // pointing elsewhere is a failed check, not an update.
        if (downloadLink.isNullOrBlank() || !isTrustedUpdateUrl(downloadLink)) {
            return Result.Failed
        }
        if (downloadDigest != null && !SHA256_DIGEST_REGEX.matches(downloadDigest)) {
            return Result.Failed
        }
        if (downloadSize !in 0..MAX_APK_BYTES) return Result.Failed
        val releaseLink = release.optText("html_url", REPO_URL)
            .takeIf { isTrustedUpdateUrl(it) } ?: REPO_URL

        return Result.Available(
            Update(
                version = version,
                info = release.optText("body"),
                releaseLink = releaseLink,
                downloadLink = downloadLink,
                downloadDigest = downloadDigest,
                downloadSize = downloadSize,
            ),
        )
    }

    private fun isNewer(candidate: String, current: String): Boolean =
        compareVersions(candidate, current) > 0

    companion object {
        const val REPO_URL = "https://github.com/riskiozora12/tachiris"
        private const val RELEASE_API_URL =
            "https://api.github.com/repos/riskiozora12/tachiris/releases/latest"
        private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
        private const val BATTERY_SAVER_CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L

        // Both names: releases up to 1.1.0 say "TachiRis x.y.z", newer
        // ones say "TachiRust x.y.z"; either marker must be recognised.
        private val VERSION_REGEX = Regex("""Tachi(?:Ris|Rust)\s+v?(\d+\.\d+\.\d+)""")
        private val SHA256_DIGEST_REGEX = Regex("sha256:[0-9a-fA-F]{64}")

        /** Hard cap for an update APK (U4); the real one is far smaller. */
        const val MAX_APK_BYTES = 300L * 1024 * 1024

        internal fun compareVersions(a: String, b: String): Int {
            val aParts = a.split(".").map { it.toIntOrNull() ?: 0 }
            val bParts = b.split(".").map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(aParts.size, bParts.size)) {
                val diff = aParts.getOrElse(i) { 0 } - bParts.getOrElse(i) { 0 }
                if (diff != 0) return diff
            }
            return 0
        }

        /**
         * U1: only https URLs on GitHub's own hosts, and for github.com
         * only this repo's paths. Redirect targets
         * (objects/release-assets.githubusercontent.com) carry no repo
         * path, so they are bound by host alone plus the digest and
         * package/certificate checks after download.
         */
        internal fun isTrustedUpdateUrl(url: String): Boolean {
            val parsed = runCatching { java.net.URI(url) }.getOrNull() ?: return false
            if (parsed.scheme != "https" || parsed.userInfo != null) return false
            return when (parsed.host?.lowercase()) {
                "github.com" -> parsed.path?.startsWith("/riskiozora12/tachiris/") == true ||
                    parsed.path == "/riskiozora12/tachiris"
                "objects.githubusercontent.com",
                "release-assets.githubusercontent.com",
                -> true
                else -> false
            }
        }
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
