package eu.kanade.tachiyomi.extension.installer

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.Service
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentSanitizer
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.extension.util.ExtensionInstallActivity
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller
import eu.kanade.tachiyomi.util.lang.use
import eu.kanade.tachiyomi.util.system.getParcelableExtraCompat
import eu.kanade.tachiyomi.util.system.getUriSize
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.util.IdentityHashMap

class PackageInstallerInstaller(private val service: Service) : Installer(service) {

    private val packageInstaller = service.packageManager.packageInstaller

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * One session at a time, held until its terminal result arrives, so a
     * second install can never overwrite [activeSession] and orphan the
     * first session's result (P10-501).
     */
    private val installMutex = Mutex()

    private val gate = InstallSessionGate()

    private data class ActiveSession(val entry: Entry, val sessionId: Int, val token: InstallSessionGate.Token)

    @Volatile
    private var activeSession: ActiveSession? = null

    // Guarded by itself; entries are identity-keyed because the same
    // download can be queued again as a new Entry after a cancel.
    private val pending = IdentityHashMap<Entry, Pair<InstallSessionGate.Token, CompletableDeferred<InstallStep>>>()

    private val packageActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val active = activeSession ?: return
            val reportedSessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
            if (reportedSessionId != -1 && reportedSessionId != active.sessionId) return
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val userAction = intent.getParcelableExtraCompat<Intent>(Intent.EXTRA_INTENT)
                        ?.run {
                            // Doesn't actually needed as the receiver is actually not exported
                            // But the warnings can't be suppressed without this
                            IntentSanitizer.Builder()
                                .allowAction(this.action!!)
                                .allowExtra(PackageInstaller.EXTRA_SESSION_ID) { id -> id == active.sessionId }
                                .allowAnyComponent()
                                .allowPackage {
                                    // There is no way to check the actual installer name so allow all.
                                    true
                                }
                                .build()
                                .sanitizeByFiltering(this)
                        }
                    if (userAction == null) {
                        logcat(LogPriority.INFO) {
                            "The system installer asked for an action it didn't provide: $intent"
                        }
                        runCatching { packageInstaller.abandonSession(active.sessionId) }
                        fallbackOrFail(active, "installer prompt unavailable")
                        return
                    }
                    userAction.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        service.startActivity(userAction)
                    } catch (e: SecurityException) {
                        // P22 D-P22-2/3: background-start / permission refusal
                        // must fail the entry, not crash the service.
                        logcat(LogPriority.WARN, e) { "System installer prompt refused" }
                        // Complete the result like the branches around this one:
                        // continueQueue alone leaves installMutex held forever
                        // and deadlocks every queued install (BUG-EXT-002).
                        runCatching { packageInstaller.abandonSession(active.sessionId) }
                        completeResult(active, InstallStep.Error)
                    } catch (e: ActivityNotFoundException) {
                        // Some devices have the system installer's confirmation screen disabled or removed
                        logcat(LogPriority.WARN, e) { "Nothing can confirm the install" }
                        runCatching { packageInstaller.abandonSession(active.sessionId) }
                        fallbackOrFail(active, e.message)
                    }
                }
                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    // SY -->
                    deleteApk(active.entry)
                    // SY <--
                    completeResult(active, InstallStep.Idle)
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    // SY -->
                    deleteApk(active.entry)
                    // SY <--
                    completeResult(active, InstallStep.Installed)
                }
                else -> {
                    val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    logcat(LogPriority.INFO) {
                        "The system installer failed ($status): $message"
                    }
                    // SY -->
                    fallbackOrFail(active, message)
                    // SY <--
                }
            }
        }
    }

    // Always ready
    override var ready = true

    override fun processEntry(entry: Entry) {
        super.processEntry(entry)
        // Register synchronously, before the coroutine runs: a cancel that
        // arrives before the session exists must find this entry (P10-501).
        val token = gate.register()
        val result = CompletableDeferred<InstallStep>()
        synchronized(pending) { pending[entry] = token to result }
        scope.launch {
            installMutex.withLock {
                try {
                    if (gate.isCancelled(token)) {
                        deleteApk(entry)
                        finish(entry, token, InstallStep.Idle)
                        return@withLock
                    }
                    val fileSize = service.getUriSize(entry.uri) ?: throw IllegalStateException()
                    val installParams = PackageInstaller.SessionParams(
                        PackageInstaller.SessionParams.MODE_FULL_INSTALL,
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        installParams.setRequireUserAction(
                            PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED,
                        )
                    }
                    installParams.setSize(fileSize)
                    val sessionId = packageInstaller.createSession(installParams)
                    activeSession = ActiveSession(entry, sessionId, token)
                    if (gate.isCancelled(token)) {
                        runCatching { packageInstaller.abandonSession(sessionId) }
                        deleteApk(entry)
                        finish(entry, token, InstallStep.Idle)
                        return@withLock
                    }

                    val inputStream = service.contentResolver.openInputStream(entry.uri)
                        ?: throw IllegalStateException()
                    val session = packageInstaller.openSession(sessionId)
                    val outputStream = session.openWrite(entry.downloadId.toString(), 0, fileSize)
                    session.use {
                        arrayOf(inputStream, outputStream).use {
                            inputStream.copyTo(outputStream)
                            session.fsync(outputStream)
                        }
                        // SY -->
                        // Keep the APK until the terminal result: deleting
                        // it here made any session failure unrecoverable.
                        // SY <--
                        // A cancel that landed during the copy wins here:
                        // abandon instead of committing a cancelled install.
                        if (!gate.tryCommit(token)) {
                            runCatching { packageInstaller.abandonSession(sessionId) }
                            finish(entry, token, InstallStep.Idle)
                            return@withLock
                        }
                        val intentSender = PendingIntent.getBroadcast(
                            service,
                            sessionId,
                            Intent(INSTALL_ACTION).setPackage(service.packageName),
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                PendingIntent.FLAG_MUTABLE
                            } else {
                                0
                            },
                        ).intentSender
                        @SuppressLint("RequestInstallPackagesPolicy")
                        session.commit(intentSender)
                    }
                    // Hold the mutex until the system reports the outcome, so
                    // the next session cannot steal this one's result.
                    finish(entry, token, result.await())
                } catch (e: Exception) {
                    logcat(LogPriority.INFO, e) { "Failed to install extension ${entry.downloadId} ${entry.uri}" }
                    activeSession?.takeIf { it.token == token }?.let {
                        // Already abandoned when the entry was cancelled mid-copy
                        runCatching { packageInstaller.abandonSession(it.sessionId) }
                    }
                    if (gate.isCancelled(token)) {
                        deleteApk(entry)
                        finish(entry, token, InstallStep.Idle)
                    } else {
                        // SY -->
                        finish(entry, token, fallbackOrFail(ActiveSession(entry, -1, token), e.message))
                        // SY <--
                    }
                }
            }
        }
    }

    override fun cancelEntry(entry: Entry): Boolean {
        val token = synchronized(pending) { pending[entry]?.first } ?: return true
        return when (gate.requestCancel(token)) {
            InstallSessionGate.CancelResult.CANCELLED_BEFORE_COMMIT -> {
                // Abandon now if the session already exists; the coroutine
                // observes the cancel and reports Idle. Returning false keeps
                // the queue on this entry until that terminal result, instead
                // of starting the next install beside this one.
                activeSession?.takeIf { it.token == token }?.let {
                    runCatching { packageInstaller.abandonSession(it.sessionId) }
                }
                false
            }
            // Too late to cancel: keep waiting so the real result (installed
            // or failed) is reported rather than a pretend cancellation.
            InstallSessionGate.CancelResult.ALREADY_COMMITTED -> false
            InstallSessionGate.CancelResult.NOT_ACTIVE -> true
        }
    }

    override fun onDestroy() {
        service.unregisterReceiver(packageActionReceiver)
        synchronized(pending) {
            pending.values.forEach { (_, result) -> result.complete(InstallStep.Error) }
            pending.clear()
        }
        scope.cancel()
        super.onDestroy()
    }

    // SY -->

    /**
     * A failed session must not end as a silent generic error: hand the
     * still-present APK to the legacy system-installer prompt once, or
     * surface the failure reason when that already happened.
     */
    private fun fallbackOrFail(active: ActiveSession, reason: String?): InstallStep {
        when (InstallFallbackGate.afterFailure(alreadyFellBack = false, userAborted = false)) {
            InstallFallbackGate.Action.FALLBACK_TO_LEGACY -> {
                logcat(LogPriority.WARN) { "Falling back to legacy installer: $reason" }
                val intent = Intent(service, ExtensionInstallActivity::class.java)
                    .setDataAndType(active.entry.uri, ExtensionInstaller.APK_MIME)
                    .putExtra(ExtensionInstaller.EXTRA_DOWNLOAD_ID, active.entry.downloadId)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                try {
                    service.startActivity(intent)
                    // The activity reports the real outcome; keep showing
                    // Installing until it does.
                    completeResult(active, InstallStep.Installing)
                    return InstallStep.Installing
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Legacy installer fallback failed" }
                    service.toast("Gagal memasang ekstensi: ${e.message ?: reason ?: "unknown"}")
                    deleteApk(active.entry)
                    completeResult(active, InstallStep.Error)
                    return InstallStep.Error
                }
            }
            else -> {
                service.toast("Gagal memasang ekstensi: ${reason ?: "unknown"}")
                deleteApk(active.entry)
                completeResult(active, InstallStep.Error)
                return InstallStep.Error
            }
        }
    }
    // SY <--

    /** Hands the system's outcome to the coroutine waiting on it. */
    private fun completeResult(active: ActiveSession, step: InstallStep) {
        val result = synchronized(pending) { pending[active.entry]?.second }
        result?.complete(step)
    }

    private fun finish(entry: Entry, token: InstallSessionGate.Token, step: InstallStep) {
        if (!gate.finish(token)) return
        synchronized(pending) { pending.remove(entry) }
        if (activeSession?.token == token) activeSession = null
        completeEntry(entry, step)
    }

    private fun deleteApk(entry: Entry) {
        runCatching { service.contentResolver.delete(entry.uri, null, null) }
    }

    init {
        ContextCompat.registerReceiver(
            service,
            packageActionReceiver,
            IntentFilter(INSTALL_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }
}

private const val INSTALL_ACTION = "PackageInstallerInstaller.INSTALL_ACTION"
