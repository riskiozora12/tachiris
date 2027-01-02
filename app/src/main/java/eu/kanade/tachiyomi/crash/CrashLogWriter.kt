package eu.kanade.tachiyomi.crash

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import eu.kanade.tachiyomi.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes a plain-text crash log into the public Download folder so the user
 * can find and share it after a crash. Best effort only: any failure here is
 * swallowed so crash handling itself never crashes.
 */
object CrashLogWriter {

    // SY -->

    /** Log file name for [now]; clear and sortable in the Download folder. */
    internal fun fileName(now: Date): String =
        "tachirust-crash-${SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US).format(now)}.txt"

    internal fun content(now: Date, threadName: String, exception: Throwable): String = buildString {
        appendLine("TachiRust crash log")
        appendLine("Time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(now)}")
        appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Thread: $threadName")
        appendLine()
        appendLine(exception.stackTraceToString())
    }

    /**
     * Writes into [dir], creating it first. Returns the file, or null when
     * the location is not writable. Never throws: crash handling must not
     * crash in a chain.
     */
    internal fun writeToDir(dir: File?, fileName: String, content: String): File? = runCatching {
        if (dir == null) return null
        dir.mkdirs()
        File(dir, fileName).also { it.writeText(content) }
    }.getOrNull()
    // SY <--

    fun write(context: Context, thread: Thread, exception: Throwable) {
        runCatching {
            val now = Date()
            val fileName = fileName(now)
            val content = content(now, thread.name, exception)
            // SY -->
            // Public Download first (MediaStore on Android 10+, scoped
            // storage, no broad permission). If that location is not
            // writable, fall back to the app-specific Download folder,
            // then internal storage, instead of losing the log.
            val written = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    writeViaMediaStore(context, fileName, content)
                } else {
                    writeDirect(fileName, content)
                }
            }.getOrDefault(false)
            if (!written) {
                writeToDir(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName, content)
                    ?: writeToDir(File(context.filesDir, "crash"), fileName, content)
            }
            // SY <--
        }
    }

    private fun writeViaMediaStore(context: Context, fileName: String, content: String): Boolean {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        // SY -->
        try {
            val stream = resolver.openOutputStream(uri) ?: return false
            stream.use { it.write(content.toByteArray()) }
        } catch (e: Exception) {
            // Do not leave a pending orphan row behind on failure.
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        // SY <--
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return true
    }

    @Suppress("DEPRECATION")
    private fun writeDirect(fileName: String, content: String): Boolean {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return writeToDir(dir, fileName, content) != null
    }
}
