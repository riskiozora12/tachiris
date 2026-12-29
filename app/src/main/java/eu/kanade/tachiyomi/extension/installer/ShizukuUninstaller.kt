package eu.kanade.tachiyomi.extension.installer

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.system.isPackageInstalled
import eu.kanade.tachiyomi.util.system.isShizukuInstalled
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.app.shizuku.IShellInterface
import mihon.app.shizuku.ShellInterface
import rikka.shizuku.Shizuku
import tachiyomi.core.common.util.system.logcat

/**
 * SY-specific file
 * Silent batch uninstall through Shizuku, for the multi-select uninstall
 * queue. Android's own uninstall intent asks once per package; the shell
 * user Shizuku runs as does not, so a queue of our own extensions can go in
 * one pass after a single Shizuku permission grant.
 *
 * Callers must only pass packages the gate in ExtensionManager approved
 * (our own store's extensions, signed with its key). Anything Shizuku
 * cannot or may not remove is reported back per package so the caller can
 * fall back to the normal Android dialog for exactly those.
 */
object ShizukuUninstaller {

    sealed interface Outcome {
        /** Shizuku removed these; [failed] still need the Android dialog. */
        data class Done(val removed: List<String>, val failed: List<String>) : Outcome

        /** Shizuku missing, not running, or permission denied: dialog for all. */
        data class Unavailable(val reason: String) : Outcome
    }

    suspend fun uninstall(
        context: Context,
        packageNames: List<String>,
        onProgress: (packageName: String, index: Int, total: Int) -> Unit,
    ): Outcome {
        if (packageNames.isEmpty()) return Outcome.Done(emptyList(), emptyList())
        if (!context.isShizukuInstalled) return Outcome.Unavailable("Shizuku not installed")
        val alive = try {
            Shizuku.pingBinder()
        } catch (e: Exception) {
            false
        }
        if (!alive) return Outcome.Unavailable("Shizuku not running")

        if (!ensurePermission()) return Outcome.Unavailable("Shizuku permission denied")

        val shell = bindShell(context)
            ?: return Outcome.Unavailable("Shizuku service did not connect")
        try {
            val removed = mutableListOf<String>()
            val failed = mutableListOf<String>()
            packageNames.forEachIndexed { index, pkgName ->
                onProgress(pkgName, index + 1, packageNames.size)
                val code = withContext(Dispatchers.IO) {
                    try {
                        shell.uninstall(pkgName)
                    } catch (e: Exception) {
                        logcat(LogPriority.WARN, e) { "Shizuku uninstall failed for $pkgName" }
                        -3
                    }
                }
                // Trust the package manager, not the exit code alone.
                if (code == 0 && !context.isPackageInstalled(pkgName)) {
                    removed += pkgName
                } else {
                    failed += pkgName
                }
            }
            return Outcome.Done(removed, failed)
        } finally {
            unbindShell(context)
        }
    }

    private suspend fun ensurePermission(): Boolean {
        val granted = try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (e: Exception) {
            false
        }
        if (granted) return true
        val result = CompletableDeferred<Boolean>()
        val listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode == PERMISSION_REQUEST_CODE) {
                    result.complete(grantResult == PackageManager.PERMISSION_GRANTED)
                    Shizuku.removeRequestPermissionResultListener(this)
                }
            }
        }
        Shizuku.addRequestPermissionResultListener(listener)
        return try {
            Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            withTimeoutOrNull(PERMISSION_TIMEOUT_MS) { result.await() } ?: false
        } catch (e: Exception) {
            false
        } finally {
            Shizuku.removeRequestPermissionResultListener(listener)
        }
    }

    private var connection: ServiceConnection? = null

    private suspend fun bindShell(context: Context): IShellInterface? {
        val deferred = CompletableDeferred<IShellInterface?>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                deferred.complete(IShellInterface.Stub.asInterface(service))
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (!deferred.isCompleted) deferred.complete(null)
            }
        }
        connection = conn
        return try {
            Shizuku.bindUserService(userServiceArgs(context), conn)
            withTimeoutOrNull(BIND_TIMEOUT_MS) { deferred.await() }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Shizuku bind for uninstall failed" }
            null
        }
    }

    private fun unbindShell(context: Context) {
        val conn = connection ?: return
        connection = null
        try {
            if (Shizuku.pingBinder()) {
                Shizuku.unbindUserService(userServiceArgs(context), conn, true)
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Shizuku unbind after uninstall failed" }
        }
    }

    private fun userServiceArgs(context: Context) = Shizuku.UserServiceArgs(
        ComponentName(context, ShellInterface::class.java),
    )
        .tag("shizuku_service")
        .processNameSuffix("shizuku_service")
        .debuggable(BuildConfig.DEBUG)
        .daemon(false)
        .version(3)

    private const val PERMISSION_REQUEST_CODE = 14046
    private const val PERMISSION_TIMEOUT_MS = 2 * 60 * 1000L
    private const val BIND_TIMEOUT_MS = 30 * 1000L
}
