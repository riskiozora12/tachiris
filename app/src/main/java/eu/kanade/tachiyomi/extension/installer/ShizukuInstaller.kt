package eu.kanade.tachiyomi.extension.installer

import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.IBinder
import androidx.core.content.ContextCompat
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.extension.util.ExtensionInstallActivity
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.app.shizuku.IShellInterface
import mihon.app.shizuku.ShellInterface
import rikka.shizuku.Shizuku
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR

class ShizukuInstaller(private val service: Service) : Installer(service) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var shellInterface: IShellInterface? = null

    private val shizukuArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(service, ShellInterface::class.java),
        )
            .tag("shizuku_service")
            .processNameSuffix("shizuku_service")
            .debuggable(BuildConfig.DEBUG)
            .daemon(false)
            .version(3)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            shellInterface = IShellInterface.Stub.asInterface(service)
            ready = true
            checkQueue()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellInterface = null
            // SY -->
            // Without this the queue kept "processing" entries into a dead
            // binder: APKs were deleted without installing and the
            // foreground service hung until timeout (NTF3-01).
            ready = false
            // SY <--
        }
    }

    private val statusIntent = PendingIntent.getBroadcast(
        service.applicationContext,
        0,
        Intent(ACTION_INSTALL_RESULT).setPackage(BuildConfig.APPLICATION_ID),
        PendingIntent.FLAG_MUTABLE,
    )

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
            val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            val packageName = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)

            if (status == PackageInstaller.STATUS_SUCCESS) {
                // SY -->
                getActiveEntry()?.let { runCatching { service.contentResolver.delete(it.uri, null, null) } }
                // SY <--
                continueQueue(InstallStep.Installed)
            } else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
                getActiveEntry()?.let { runCatching { service.contentResolver.delete(it.uri, null, null) } }
                continueQueue(InstallStep.Idle)
            } else {
                logcat(LogPriority.INFO) { "Shizuku failed to install $packageName ($status): $message" }
                // SY -->
                // Fall back to the system installer prompt with the APK
                // still present instead of a silent generic error.
                service.toast("Shizuku gagal memasang, memakai installer sistem")
                fallbackToSystemInstaller()
                // SY <--
            }
        }
    }

    private val shizukuDeadListener = Shizuku.OnBinderDeadListener {
        logcat { "Shizuku was killed prematurely" }
        // SY -->
        shellInterface = null
        ready = false
        fallbackToSystemInstaller()
        // SY <--
    }

    private val shizukuPermissionListener = object : Shizuku.OnRequestPermissionResultListener {
        override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
            if (requestCode == SHIZUKU_PERMISSION_REQUEST_CODE) {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    checkQueue()
                    Shizuku.bindUserService(shizukuArgs, connection)
                } else {
                    // SY -->
                    // Permission denied: use the system installer prompt
                    fallbackToSystemInstaller()
                    // SY <--
                }
                Shizuku.removeRequestPermissionResultListener(this)
            }
        }
    }

    fun initShizuku() {
        // SY -->
        if (ready && shellInterface != null) return
        ready = false
        // SY <--
        if (!Shizuku.pingBinder()) {
            logcat(LogPriority.ERROR) { "Shizuku is not ready to use" }
            service.toast(MR.strings.ext_installer_shizuku_stopped)
            // SY -->
            fallbackToSystemInstaller()
            // SY <--
            return
        }

        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            Shizuku.bindUserService(shizukuArgs, connection)
        } else {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
        }
    }

    override var ready = false

    // SY -->

    /**
     * Shizuku is unavailable or permission was denied: hand queued entries
     * to the system installer (with its Android prompt) instead of failing.
     * Extensions still end up system-installed either way.
     */
    private fun fallbackToSystemInstaller() {
        // SY -->
        ready = false
        // SY <--
        val entries = drainEntries()
        if (entries.isEmpty()) {
            notifyQueueEmpty()
            return
        }
        logcat(LogPriority.WARN) { "Falling back to system installer for ${entries.size} extension(s)" }
        for (entry in entries) {
            val intent = Intent(service, ExtensionInstallActivity::class.java)
                .setDataAndType(entry.uri, ExtensionInstaller.APK_MIME)
                .putExtra(ExtensionInstaller.EXTRA_DOWNLOAD_ID, entry.downloadId)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                service.startActivity(intent)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "System installer fallback failed" }
                // SY -->
                service.toast("Gagal memasang ekstensi: ${e.message ?: "unknown"}")
                runCatching { service.contentResolver.delete(entry.uri, null, null) }
                // SY <--
            }
        }
        notifyQueueEmpty()
    }
    // SY <--

    override fun processEntry(entry: Entry) {
        super.processEntry(entry)
        scope.launch {
            // SY -->
            val shell = shellInterface
            if (ShizukuEntryGate.decide(shellAvailable = shell != null) ==
                ShizukuEntryGate.Action.FALLBACK_TO_SYSTEM_INSTALLER
            ) {
                // Binder died after the queue started: hand every remaining
                // entry (this one included) to the system installer instead
                // of deleting the APK and stalling the queue (NTF3-01).
                logcat(LogPriority.WARN) { "Shizuku shell unavailable, falling back to system installer" }
                ready = false
                fallbackToSystemInstaller()
                return@launch
            }
            // SY <--
            try {
                service.contentResolver.openAssetFileDescriptor(entry.uri, "r").use {
                    // SY -->
                    checkNotNull(shell).install(it, statusIntent.intentSender)
                    // SY <--
                }
                // SY -->
                // Keep the APK until the result arrives so a Shizuku
                // failure can still fall back to the system installer.
                // SY <--
            } catch (e: Exception) {
                logcat(LogPriority.INFO, e) { "Failed to install extension ${entry.downloadId} ${entry.uri}" }
                // SY -->
                service.toast("Shizuku gagal memasang, memakai installer sistem")
                fallbackToSystemInstaller()
                // SY <--
            }
        }
    }

    // Don't cancel if entry is already started installing
    override fun cancelEntry(entry: Entry): Boolean = getActiveEntry() != entry

    override fun onDestroy() {
        Shizuku.removeBinderDeadListener(shizukuDeadListener)
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        if (Shizuku.pingBinder()) {
            try {
                Shizuku.unbindUserService(shizukuArgs, connection, true)
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Failed to unbind shizuku service" }
            }
        }
        service.unregisterReceiver(receiver)
        logcat { "ShizukuInstaller destroy" }
        scope.cancel()
        super.onDestroy()
    }

    init {
        Shizuku.addBinderDeadListener(shizukuDeadListener)

        ContextCompat.registerReceiver(
            service,
            receiver,
            IntentFilter(ACTION_INSTALL_RESULT),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        initShizuku()
    }
}

private const val SHIZUKU_PERMISSION_REQUEST_CODE = 14045
const val ACTION_INSTALL_RESULT = "${BuildConfig.APPLICATION_ID}.ACTION_INSTALL_RESULT"
