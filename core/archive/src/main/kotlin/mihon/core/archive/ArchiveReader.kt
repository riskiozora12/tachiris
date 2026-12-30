package mihon.core.archive

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import me.zhanghai.android.libarchive.ArchiveException
import java.io.Closeable
import java.io.InputStream

class ArchiveReader(pfd: ParcelFileDescriptor, /* SY --> */val getDecryptedPassword: (() -> ByteArray)?/* SY <-- */) : Closeable {
    val size = pfd.statSize
    val address = Os.mmap(0, size, OsConstants.PROT_READ, OsConstants.MAP_PRIVATE, pfd.fileDescriptor, 0)

    // SY -->
    var encrypted: Boolean = false
        private set
    var wrongPassword: Boolean? = null
        private set
    val archiveHashCode = pfd.hashCode()
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    init {
        // SY -->
        try {
            checkEncryptionStatus()
        } catch (e: Exception) {
            // A rejected archive (e.g. entry-count bomb) must not leak the mmap.
            Os.munmap(address, size)
            throw e
        }
        // SY <--
    }
    // SY <--

    // P26-805: decrypt the passphrase once per reader, not per entry stream.
    private val cachedPassword: (() -> ByteArray)? by lazy {
        getDecryptedPassword?.let { provider ->
            val bytes = provider()
            ({ bytes })
        }
    }

    fun <T> useEntries(block: (Sequence<ArchiveEntry>) -> T): T {
        check(!closed.get()) { "ArchiveReader is closed" }
        return ArchiveInputStream(
            address,
            size,
            if (encrypted) cachedPassword else null,
        ).use { block(generateSequence { it.getNextEntry() }) }
    }

    // SY -->

    /**
     * Every entry's name and uncompressed size, read back in full. Throws on a
     * truncated or unreadable archive instead of reporting what the header
     * claims.
     */
    fun entrySizes(): List<Pair<String, Long>> {
        check(!closed.get()) { "ArchiveReader is closed" }
        val archive = ArchiveInputStream(
            address,
            size,
            if (encrypted) getDecryptedPassword else null,
        )
        return archive.use { stream ->
            buildList {
                val buffer = ByteArray(8192)
                while (true) {
                    val entry = stream.getNextEntry() ?: break
                    var entrySize = 0L
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        entrySize += read
                    }
                    add(entry.name to entrySize)
                }
            }
        }
    }
    // SY <--

    fun getInputStream(entryName: String): InputStream? {
        check(!closed.get()) { "ArchiveReader is closed" }
        val archive = ArchiveInputStream(address, size, if (encrypted) cachedPassword else null)
        try {
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (entry.name == entryName) {
                    return archive
                }
            }
        } catch (e: ArchiveException) {
            archive.close()
            throw e
        }
        archive.close()
        return null
    }

    // SY -->
    private fun checkEncryptionStatus() {
        val archive = ArchiveInputStream(address, size, null)
        val encryptedEntries = mutableListOf<String>()
        try {
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (entry.isEncrypted) {
                    encrypted = true
                    encryptedEntries.add(entry.name)
                }
            }
        } catch (e: ArchiveException) {
            archive.close()
            throw e
        }
        archive.close()
        if (encrypted) isPasswordIncorrect(encryptedEntries)
    }

    private fun isPasswordIncorrect(entryNames: List<String>) {
        // A 0-byte first entry proves nothing; try entries until one yields bytes.
        // If none do, wrongPassword stays null (unknown), not false (P23-CBZ-07).
        for (entryName in entryNames) {
            try {
                val read = getInputStream(entryName).use { stream ->
                    stream?.read(ByteArray(8192)) ?: -1
                }
                if (read > 0) {
                    wrongPassword = false
                    return
                }
            } catch (e: ArchiveException) {
                if (e.message == "Incorrect passphrase") {
                    wrongPassword = true
                    return
                }
                throw e
            }
        }
    }
    // SY <--

    override fun close() {
        // Idempotent: a second munmap could unmap an unrelated mapping
        // that reused the address.
        if (!closed.compareAndSet(false, true)) return
        // P26-805: wipe the cached passphrase copy.
        runCatching { cachedPassword?.invoke()?.fill(0) }
        Os.munmap(address, size)
    }
}
