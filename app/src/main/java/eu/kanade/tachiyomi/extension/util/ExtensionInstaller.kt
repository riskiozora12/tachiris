package eu.kanade.tachiyomi.extension.util

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import dev.zacsweers.metro.Inject
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.extension.installer.InstallFallbackGate
import eu.kanade.tachiyomi.extension.installer.Installer
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.hasMiuiPackageInstaller
import eu.kanade.tachiyomi.util.system.isPackageInstalled
import eu.kanade.tachiyomi.util.system.isShizukuInstalled
import eu.kanade.tachiyomi.util.system.launchRequestPackageInstallsPermission
import eu.kanade.tachiyomi.util.system.startActivityOrToast
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import rikka.shizuku.Shizuku
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The installer which installs, updates and uninstalls the extensions.
 *
 * @param context The application context.
 */
@Inject
class ExtensionInstaller(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val context: Context,
    basePreferences: BasePreferences,
    networkHelper: NetworkHelper,
) {

    // SY -->
    private val registry = InstallJobRegistry()
    private val nextDownloadId = AtomicLong(System.currentTimeMillis())

    // SY <--
    private val extensionInstaller = basePreferences.extensionInstaller

    private val httpClient: OkHttpClient by lazy {
        /* SY --> */ networkHelper.secureClient /* SY <-- */
    }

    // SY -->
    fun installerMode(): BasePreferences.ExtensionInstaller = extensionInstaller.get()

    /** Shizuku can install silently as a system app only while its binder
     *  is alive and permission was granted. */
    fun isShizukuReady(): Boolean = try {
        context.isShizukuInstalled && Shizuku.pingBinder() &&
            Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) {
        logcat(LogPriority.INFO, e) { "Shizuku readiness check failed" }
        false
    }

    private fun isShizukuAlive(): Boolean = try {
        context.isShizukuInstalled && Shizuku.pingBinder()
    } catch (e: Exception) {
        false
    }
    // SY <--

    /**
     * Adds the given extension to the downloads queue and returns an observable containing its
     * step in the installation process.
     *
     * @param extension The listing to install, whose apk must be signed with its store's key.
     * @param isUpdateForPrivatelyInstalled If this is an update for a privately installed extension
     */
    fun downloadAndInstall(
        extension: Extension.Available,
        isUpdateForPrivatelyInstalled: Boolean = false,
    ): Flow<InstallStep> {
        // SY -->
        // Unique id per attempt (a package-name hash collides across
        // packages) and a unique tmp file, so a cancelled attempt that is
        // still unwinding can never truncate its replacement's download.
        val downloadId = nextDownloadId.incrementAndGet()
        val step = MutableStateFlow<InstallStep>(InstallStep.Pending)
        var previous: InstallJobRegistry.Entry? = null
        // SY <--
        // SY -->
        // LAZY + register-before-start: a second call can never slip in
        // between launch and registration and lose track of this job.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            // SY <--
            // SY -->
            // Wait for the cancelled attempt to actually stop before
            // touching the network/installer queue for this package.
            previous?.job?.join()
            val tmpFile = File(
                context.cacheDir,
                "extension_${extension.pkgName}_${UUID.randomUUID()}.apk",
            )
            // SY <--
            try {
                step.value = InstallStep.Downloading
                val request = Request.Builder().url(extension.apkUrl).build()
                httpClient.newCall(request).await().use { response ->
                    if (!response.isSuccessful) {
                        throw Exception("Failed to download extension")
                    }
                    // Interruptible so cancelInstall stops the body read too
                    runInterruptible {
                        // Cap before signature validation: a hostile or
                        // broken index must not fill the cache with a
                        // giant "APK". Real extensions are a few MB.
                        val declared = response.body.contentLength()
                        if (declared > MAX_EXTENSION_APK_BYTES) {
                            throw Exception("Extension APK too large")
                        }
                        response.body.byteStream().use { input ->
                            tmpFile.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var total = 0L
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    total += read
                                    if (total > MAX_EXTENSION_APK_BYTES) {
                                        throw Exception("Extension APK too large")
                                    }
                                    output.write(buffer, 0, read)
                                }
                            }
                        }
                    }
                }

                // SY -->
                // The index names the apk, but nothing ties what's served
                // there to the listing: check package, version code,
                // manifest content warning and the store's key together.
                val packageInfo = ExtensionLoader.getArchivePackageInfo(context, tmpFile)
                val rejection = if (packageInfo == null) {
                    "is not a readable APK"
                } else {
                    ExtensionApkValidator.rejection(
                        listingPkgName = extension.pkgName,
                        listingVersionCode = extension.versionCode,
                        listingContentWarning = extension.contentWarning,
                        storeSigningKey = extension.store.signingKey,
                        apkPkgName = packageInfo.packageName,
                        apkVersionCode = androidx.core.content.pm.PackageInfoCompat
                            .getLongVersionCode(packageInfo),
                        apkContentWarning = ExtensionLoader.archiveContentWarning(packageInfo),
                        apkSignatures = ExtensionLoader.getSignatures(packageInfo).orEmpty(),
                    )
                }
                if (packageInfo == null || rejection != null) {
                    tmpFile.delete()
                    throw Exception(
                        "Extension from ${extension.store.name} $rejection",
                    )
                }
                // SY <--

                ensureActive()
                step.value = InstallStep.Installing
                installApk(downloadId, tmpFile, packageInfo, isUpdateForPrivatelyInstalled)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // SY -->
                // A refused background FGS start (K7-01) and every other
                // failure here leave the downloaded APK behind otherwise;
                // the install service/activity only own the file once
                // they actually started, which is the no-exception path.
                tmpFile.delete()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e is android.app.ForegroundServiceStartNotAllowedException
                ) {
                    logcat(LogPriority.WARN, e) {
                        "Install service start refused from background; " +
                            "battery-optimization exemption missing?"
                    }
                } else {
                    logcat(LogPriority.INFO, e)
                }
                // SY <--
                // SY -->
                // Never fail silently: the retry icon alone told the user
                // nothing about why the in-app install failed.
                e.message?.let { context.toast(it) }
                // SY <--
                step.value = InstallStep.Error
            }
        }

        // SY -->
        previous = registry.register(extension.pkgName, job, step, downloadId)
        previous?.let {
            it.job.cancel()
            Installer.cancelInstallQueue(it.downloadId)
        }
        job.start()

        return step.asStateFlow()
            .onCompletion {
                // Identity-checked: a late-finishing old flow must not evict
                // the replacement job (that made Cancel a no-op).
                registry.unregister(extension.pkgName, job, downloadId)
                job.cancel()
            }
        // SY <--
    }

    /**
     * Starts an intent to install the extension at the given uri.
     *
     * @param tempFile The file of the extension to install. Delete after use.
     * @param packageInfo The package info already read from [tempFile].
     * @param isUpdateForPrivatelyInstalled If this install is an update for a privately installed extension
     */
    private fun installApk(
        downloadId: Long,
        tempFile: File,
        packageInfo: PackageInfo,
        isUpdateForPrivatelyInstalled: Boolean = false,
    ) {
        if (isUpdateForPrivatelyInstalled) {
            installApkPrivately(downloadId, tempFile, packageInfo)
            return
        }

        // SY -->
        // Shizuku chosen but not running: fall back to the system installer
        // with its prompt instead of failing. If Shizuku is alive but
        // permission is missing, its own permission request runs first and
        // a denial falls back inside ShizukuInstaller.
        val chosen = extensionInstaller.get()
        val installer = if (
            chosen == BasePreferences.ExtensionInstaller.SHIZUKU && !isShizukuAlive()
        ) {
            logcat(LogPriority.WARN) { "Shizuku not available, using system installer" }
            if (context.hasMiuiPackageInstaller) {
                BasePreferences.ExtensionInstaller.LEGACY
            } else {
                BasePreferences.ExtensionInstaller.PACKAGEINSTALLER
            }
        } else {
            chosen
        }
        // SY <--
        // SY -->
        // Without the "install unknown apps" grant the system installer
        // paths fail (the same APK installs from a file manager that
        // already holds the grant). Ask for the grant up front and say
        // why, instead of downloading and then failing silently.
        if (InstallFallbackGate.beforeInstall(
                requiresSystemPermission = installer.requiresSystemPermission,
                canRequestPackageInstalls = context.packageManager.canRequestPackageInstalls(),
            ) == InstallFallbackGate.Action.REQUEST_INSTALL_PERMISSION
        ) {
            context.toast(
                "Izin memasang aplikasi belum diberikan. Aktifkan untuk TachiRust, " +
                    "lalu ketuk pasang lagi.",
            )
            context.launchRequestPackageInstallsPermission()
            throw IllegalStateException()
        }
        // SY <--
        when (installer) {
            BasePreferences.ExtensionInstaller.LEGACY -> {
                val intent = Intent(context, ExtensionInstallActivity::class.java)
                    .setDataAndType(tempFile.getUriCompat(context), APK_MIME)
                    .putExtra(EXTRA_DOWNLOAD_ID, downloadId)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)

                context.startActivity(intent)
            }

            BasePreferences.ExtensionInstaller.PRIVATE -> {
                installApkPrivately(downloadId, tempFile, packageInfo)
            }

            else -> {
                val intent = ExtensionInstallService.getIntent(
                    context,
                    downloadId,
                    tempFile.getUriCompat(context),
                    installer,
                )
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }

    private fun installApkPrivately(downloadId: Long, tempFile: File, packageInfo: PackageInfo) {
        try {
            ExtensionLoader.installPrivateExtensionFile(context, tempFile, packageInfo)
            updateInstallStep(downloadId, InstallStep.Installed)
        } catch (e: Exception) {
            logcat(LogPriority.INFO, e) { "Failed to install extension privately" }
            updateInstallStep(downloadId, InstallStep.Error)
        }

        tempFile.delete()
    }

    /**
     * Cancels extension install and remove from download manager and installer.
     */
    fun cancelInstall(pkgName: String) {
        // SY -->
        val active = registry.cancel(pkgName)
        active?.job?.cancel()
        Installer.cancelInstallQueue(active?.downloadId ?: pkgName.hashCode().toLong())
        // SY <--
    }

    /**
     * Starts an intent to uninstall the extension by the given package name.
     *
     * @param pkgName The package name of the extension to uninstall
     */
    fun uninstallApk(pkgName: String) {
        if (context.isPackageInstalled(pkgName)) {
            @Suppress("DEPRECATION")
            val intent = Intent(Intent.ACTION_UNINSTALL_PACKAGE, "package:$pkgName".toUri())
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivityOrToast(intent)
        } else {
            ExtensionLoader.uninstallPrivateExtension(context, pkgName)
            ExtensionInstallReceiver.notifyRemoved(context, pkgName)
        }
    }

    /**
     * Sets the step of the installation of an extension.
     *
     * @param downloadId The id of the download.
     * @param step New install step.
     */
    fun updateInstallStep(downloadId: Long, step: InstallStep) {
        registry.step(downloadId)?.let { it.value = step }
    }

    companion object {
        const val APK_MIME = "application/vnd.android.package-archive"
        const val EXTRA_DOWNLOAD_ID = "ExtensionInstaller.extra.DOWNLOAD_ID"
    }
}

// SY -->

/**
 * Active install attempts keyed by package, with steps keyed by the unique
 * download id. Removal is identity-checked so a superseded attempt finishing
 * late cannot evict (and un-cancel) its replacement.
 */
internal class InstallJobRegistry {
    class Entry(val job: Job, val step: MutableStateFlow<InstallStep>, val downloadId: Long)

    private val byPackage = ConcurrentHashMap<String, Entry>()
    private val stepsById = ConcurrentHashMap<Long, MutableStateFlow<InstallStep>>()

    /** Registers [job]; returns the superseded entry for the package, if any. */
    fun register(
        pkgName: String,
        job: Job,
        step: MutableStateFlow<InstallStep>,
        downloadId: Long,
    ): Entry? {
        stepsById[downloadId] = step
        return byPackage.put(pkgName, Entry(job, step, downloadId))
    }

    fun unregister(pkgName: String, job: Job, downloadId: Long) {
        byPackage.computeIfPresent(pkgName) { _, entry -> if (entry.job === job) null else entry }
        // Ids are unique per attempt, so this cannot drop a replacement's step.
        stepsById.remove(downloadId)
    }

    fun cancel(pkgName: String): Entry? = byPackage.remove(pkgName)

    fun step(downloadId: Long): MutableStateFlow<InstallStep>? = stepsById[downloadId]
}
// SY <--

private const val MAX_EXTENSION_APK_BYTES = 64L * 1024 * 1024
