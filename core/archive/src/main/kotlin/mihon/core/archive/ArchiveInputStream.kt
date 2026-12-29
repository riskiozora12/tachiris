package mihon.core.archive

import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import me.zhanghai.android.libarchive.ArchiveException
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.concurrent.Volatile
import mihon.core.archive.ArchiveEntry as MihonArchiveEntry

class ArchiveInputStream(
    buffer: Long,
    size: Long,
    // SY -->
    getDecryptedPassword: (() -> ByteArray)?,
    // SY <--
) : InputStream() {
    // SY -->
    private val limiter = ArchiveReadLimiter(size)
    // SY <--

    private val lock = Any()

    @Volatile
    private var isClosed = false

    private val archive = Archive.readNew()

    init {
        try {
            // SY -->
            if (getDecryptedPassword != null) {
                Archive.readAddPassphrase(archive, getDecryptedPassword())
            }
            // SY <--
            Archive.setCharset(archive, Charsets.UTF_8.name().toByteArray())
            Archive.readSupportFilterAll(archive)
            Archive.readSupportFormatAll(archive)
            Archive.readOpenMemoryUnsafe(archive, buffer, size)
        } catch (e: ArchiveException) {
            close()
            throw e
        }
    }

    private val oneByteBuffer = ByteBuffer.allocateDirect(1)

    override fun read(): Int {
        read(oneByteBuffer)
        // SY -->
        if (oneByteBuffer.hasRemaining()) limiter.onBytes(1)
        // SY <--
        return if (oneByteBuffer.hasRemaining()) oneByteBuffer.get().toUByte().toInt() else -1
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        val buffer = ByteBuffer.wrap(b, off, len)
        val result = Archive.readData(archive, buffer)
        if (result < 0) throw java.io.IOException("Archive read failed: $result")
        val read = buffer.position() - off
        // SY -->
        if (read > 0) limiter.onBytes(read)
        // SY <--
        return if (read > 0) read else -1
    }

    private fun read(buffer: ByteBuffer) {
        buffer.clear()
        val result = Archive.readData(archive, buffer)
        if (result < 0) throw java.io.IOException("Archive read failed: $result")
        buffer.flip()
    }

    override fun close() {
        synchronized(lock) {
            if (isClosed) return
            isClosed = true
        }

        Archive.readFree(archive)
    }

    fun getNextEntry(): MihonArchiveEntry? {
        return Archive.readNextHeader(archive).takeUnless { it == 0L }?.let { entry ->
            val name = ArchiveEntry.pathnameUtf8(entry) ?: ArchiveEntry.pathname(entry)?.let { bytes ->
                // Non-UTF8 names (Shift-JIS/CP437) mojibake with plain decode (D-P23-CBZ-2)
                runCatching {
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                }.getOrElse {
                    runCatching { String(bytes, charset("Shift_JIS")) }
                        .getOrElse { bytes.decodeToString() }
                }
            } ?: return null
            // SY -->
            limiter.onEntry()
            // SY <--
            val isFile = ArchiveEntry.filetype(entry) == ArchiveEntry.AE_IFREG
            // SY -->
            val isEncrypted = ArchiveEntry.isEncrypted(entry)
            // SY <--
            MihonArchiveEntry(
                name,
                isFile,
                // SY -->
                isEncrypted,
                // SY <--
            )
        }
    }
}
