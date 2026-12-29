package eu.kanade.tachiyomi.ui.more

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.extension.util.ExtensionInstallService
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.ProgressListener
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.newCachelessCallWithProgress
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.startActivityOrToast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.File

@AssistedInject
class NewUpdateScreenModel(
    @Assisted changelogInfo: String,
    @Assisted private val downloadLink: String,
    // SY -->
    @Assisted private val downloadDigest: String?,
    @Assisted private val downloadSize: Long,
    // SY <--
    private val context: Context,
    private val network: NetworkHelper,
    private val preferences: BasePreferences,
    // SY -->
    private val extensionInstaller: ExtensionInstaller,
    // SY <--
) : ViewModel() {

    val state: StateFlow<NewUpdateScreenModel.State>
        field = MutableStateFlow<NewUpdateScreenModel.State>(State(changelogInfo = changelogInfo))

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(
            changelogInfo: String,
            downloadLink: String,
            downloadDigest: String?,
            downloadSize: Long,
        ): NewUpdateScreenModel
    }

    // SY: internal cache, not externalCacheDir: the downloaded apk must
    // not sit in shared storage where another app with all-files access
    // can swap it between download and install (U1 TOCTOU). It is still
    // re-verified at install time below.
    private val apkFile: File
        get() = File(context.cacheDir, "update.apk")

    private var downloadJob: Job? = null

    fun startDownload() {
        if (downloadJob?.isActive == true) return

        downloadJob = viewModelScope.launch {
            state.update { it.copy(downloadProgress = 0, stage = Stage.Downloading) }
            try {
                withContext(Dispatchers.IO) { downloadApk() }
                state.update { it.copy(downloadProgress = 100, stage = Stage.Downloaded) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
                apkFile.delete()
                state.update { it.copy(stage = Stage.Failed) }
            }
        }
    }

    private suspend fun downloadApk() {
        val progressListener = object : ProgressListener {
            // Progress of the download
            var savedProgress = 0

            // Keep track of the last update sent to avoid updating the state too often.
            var lastTick = 0L

            override fun update(bytesRead: Long, contentLength: Long, done: Boolean) {
                // U4: contentLength can be -1 (chunked); never divide by it.
                val total = when {
                    contentLength > 0 -> contentLength
                    downloadSize > 0 -> downloadSize
                    else -> return
                }
                val progress = (100 * (bytesRead.toFloat() / total)).toInt().coerceIn(0, 100)
                val currentTime = System.currentTimeMillis()
                if (progress > savedProgress && currentTime - 200 > lastTick) {
                    savedProgress = progress
                    lastTick = currentTime
                    state.update { it.copy(downloadProgress = progress) }
                }
            }
        }

        // U1: re-validate here too; the route arguments could have been
        // restored from saved state written by an older build.
        check(eu.kanade.tachiyomi.data.updater.TachiRisUpdateChecker.isTrustedUpdateUrl(downloadLink)) {
            "Update download URL is not a trusted GitHub https URL"
        }
        val response = network.client.newCachelessCallWithProgress(GET(downloadLink), progressListener).awaitSuccess()
        response.use {
            // Redirects must stay on trusted https hosts as well.
            check(
                eu.kanade.tachiyomi.data.updater.TachiRisUpdateChecker
                    .isTrustedUpdateUrl(it.request.url.toString()),
            ) { "Update download redirected to an untrusted URL" }
            val declared = it.body.contentLength()
            check(declared <= eu.kanade.tachiyomi.data.updater.TachiRisUpdateChecker.MAX_APK_BYTES) {
                "Update apk is implausibly large"
            }
            copyBoundedWithDigest(it.body.byteStream(), apkFile, downloadSize, downloadDigest)
        }
        // SY -->
        // H-NEW-003: never offer to install an apk that is not a newer
        // build of this app signed with this app's own certificate. The
        // silent Shizuku route would otherwise install whatever file ended
        // up at apkFile, including a different package swapped in through
        // shared external cache.
        if (!isVerifiedUpdateApk()) {
            apkFile.delete()
            throw IllegalStateException("Update apk failed package/certificate verification")
        }
        // SY <--
    }

    // SY -->
    private fun isVerifiedUpdateApk(): Boolean {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val pm = context.packageManager
        val candidate = pm.getPackageArchiveInfo(apkFile.absolutePath, flags) ?: return false
        val installed = runCatching { pm.getPackageInfo(context.packageName, flags) }
            .getOrNull() ?: return false
        return isAcceptableUpdate(
            candidatePackage = candidate.packageName,
            candidateVersionCode = PackageInfoCompat.getLongVersionCode(candidate),
            candidateSignatures = ExtensionLoader.getSignatures(candidate).orEmpty(),
            ownPackage = context.packageName,
            ownVersionCode = PackageInfoCompat.getLongVersionCode(installed),
            ownSignatures = ExtensionLoader.getSignatures(installed).orEmpty(),
        )
    }
    // SY <--

    fun skipUpdate(versionName: String) {
        downloadJob?.cancel()
        preferences.skippedAppUpdate.set(versionName)
    }

    fun installUpdate() {
        // SY -->
        // Re-verify at install time: the file sits in external cache
        // between download and install and could have been swapped.
        if (!isVerifiedUpdateApk()) {
            apkFile.delete()
            state.update { it.copy(stage = Stage.Failed) }
            return
        }
        // SY <--
        // Shizuku chosen and ready: install silently, still as a system
        // app. Otherwise the normal system prompt below.
        if (
            extensionInstaller.installerMode() == BasePreferences.ExtensionInstaller.SHIZUKU &&
            extensionInstaller.isShizukuReady()
        ) {
            val intent = ExtensionInstallService.getIntent(
                context,
                APP_UPDATE_DOWNLOAD_ID,
                apkFile.getUriCompat(context),
                BasePreferences.ExtensionInstaller.SHIZUKU,
            )
            ContextCompat.startForegroundService(context, intent)
            return
        }
        // SY <--
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkFile.getUriCompat(context), ExtensionInstaller.APK_MIME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        context.startActivityOrToast(intent)
    }

    @Immutable
    data class State(
        val changelogInfo: String,
        val downloadProgress: Int = 0,
        val stage: Stage = Stage.Available,
    )

    // SY -->
    companion object {
        private const val APP_UPDATE_DOWNLOAD_ID = -987654321L
    }
    // SY <--

    enum class Stage {
        Available,
        Downloading,
        Downloaded,
        Failed,
    }
}

// SY -->

/**
 * An update apk is acceptable only as a strictly newer build of the same
 * package, sharing at least one signing certificate with the installed
 * app (certificate continuity, H-NEW-003). Signature comparison is
 * case-insensitive hex.
 */
internal fun isAcceptableUpdate(
    candidatePackage: String?,
    candidateVersionCode: Long,
    candidateSignatures: List<String>,
    ownPackage: String,
    ownVersionCode: Long,
    ownSignatures: List<String>,
): Boolean {
    if (candidatePackage != ownPackage) return false
    if (candidateVersionCode <= ownVersionCode) return false
    if (candidateSignatures.isEmpty() || ownSignatures.isEmpty()) return false
    val own = ownSignatures.mapTo(mutableSetOf()) { it.lowercase() }
    return candidateSignatures.any { it.lowercase() in own }
}
// SY <--

// SY -->

/**
 * Streams [input] to [target] with a hard size cap, verifying the
 * expected size and sha256 digest (GitHub asset digest) when known.
 * A mismatch deletes the partial file and throws, so a tampered or
 * truncated download is never offered for install (U1/U4).
 */
internal fun copyBoundedWithDigest(
    input: java.io.InputStream,
    target: File,
    expectedSize: Long,
    expectedDigest: String?,
    maxBytes: Long = eu.kanade.tachiyomi.data.updater.TachiRisUpdateChecker.MAX_APK_BYTES,
) {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    var total = 0L
    try {
        target.outputStream().use { out ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                check(total <= maxBytes) { "Update apk exceeds size cap" }
                digest.update(buffer, 0, read)
                out.write(buffer, 0, read)
            }
        }
        check(expectedSize <= 0 || total == expectedSize) {
            "Update apk size mismatch: got $total, expected $expectedSize"
        }
        if (expectedDigest != null) {
            val actual = "sha256:" + digest.digest().joinToString("") { "%02x".format(it) }
            check(actual.equals(expectedDigest, ignoreCase = true)) {
                "Update apk digest mismatch"
            }
        }
    } catch (e: Exception) {
        target.delete()
        throw e
    }
}
// SY <--
