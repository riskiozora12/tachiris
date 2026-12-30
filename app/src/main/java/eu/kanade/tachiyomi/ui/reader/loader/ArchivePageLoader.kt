package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mihon.core.archive.ArchiveReader
import tachiyomi.core.common.util.system.ImageUtil
import java.io.File

/**
 * Loader used to load a chapter from an archive file.
 *
 * Entries are materialised lazily, one page at a time (P21-RC-03): preloading the next
 * chapter must not extract or load the whole archive before it is read. The reader mode
 * is captured once, so changing the preference mid-chapter cannot empty the page list.
 */
internal class ArchivePageLoader(
    private val reader: ArchiveReader,
    private val context: Context,
    readerPreferences: ReaderPreferences,
) : PageLoader() {
    // SY -->
    private val mutex = Mutex()
    private val mode = readerPreferences.archiveReaderMode.get()
    private val tmpDir = File(context.externalCacheDir, "reader_${reader.archiveHashCode}")

    init {
        reader.wrongPassword?.let { wrongPassword ->
            if (wrongPassword) {
                error("Incorrect archive password")
            }
        }
    }

    override var isLocal: Boolean = true

    override suspend fun getPages(): List<ReaderPage> = reader.useEntries { entries ->
        entries
            .filter {
                it.isFile && !it.name.substringAfterLast('/').startsWith(".") &&
                    !it.name.startsWith("__MACOSX/") &&
                    ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! }
            }
            .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
            .mapIndexed { i, entry ->
                val entryName = entry.name
                ReaderPage(i).apply {
                    stream = {
                        when (mode) {
                            ReaderPreferences.ArchiveReaderMode.CACHE_TO_DISK -> {
                                val file = synchronized(mutex) {
                                    tmpDir.mkdirs()
                                    File(tmpDir, "%06d_%s".format(i, entryName.substringAfterLast("/"))).also { out ->
                                        if (!out.exists()) {
                                            val tmp = File(tmpDir, out.name + ".tmp")
                                            tmp.outputStream().use { output ->
                                                reader.getInputStream(entryName)?.use { it.copyTo(output) }
                                            }
                                            if (!tmp.renameTo(out)) {
                                                tmp.inputStream().use { input ->
                                                    out.outputStream().use { input.copyTo(it) }
                                                }
                                                tmp.delete()
                                            }
                                        }
                                    }
                                }
                                file.inputStream()
                            }
                            // mmap-backed stream is cheap; retaining a full
                            // ByteArray per page (plus a copy per open) is not.
                            ReaderPreferences.ArchiveReaderMode.LOAD_INTO_MEMORY ->
                                reader.getInputStream(entryName)!!
                            else -> reader.getInputStream(entryName)!!
                        }
                    }
                    status = Page.State.Ready
                }
            }
            .toList()
    }

    override suspend fun loadPage(page: ReaderPage) {
        check(!isRecycled)
    }

    override fun recycle() {
        super.recycle()
        reader.close()
        // SY -->
        val dir = tmpDir
        CoroutineScope(Dispatchers.IO).launch { dir.deleteRecursively() }
        // SY <--
    }
}
