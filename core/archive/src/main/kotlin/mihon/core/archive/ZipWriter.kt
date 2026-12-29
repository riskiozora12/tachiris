package mihon.core.archive

import android.content.Context
import android.system.Os
import android.system.StructStat
import com.hippo.unifile.UniFile
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import me.zhanghai.android.libarchive.ArchiveEntry.AE_IFREG
import me.zhanghai.android.libarchive.ArchiveException
import java.io.Closeable
import java.nio.ByteBuffer

class ZipWriter(
    val context: Context,
    file: UniFile,
    // SY -->
    encryptInfo: (() -> EncryptInfo)? = null,
    // SY <--
) : Closeable {
    // SY -->
    class EncryptInfo(
        val encryptAlgo: ByteArray,
        val decryptedPassword: ByteArray,
    )
    // SY <--

    private val pfd = file.openFileDescriptor(context, "wt")
    private val archive = Archive.writeNew()
    private val entry = ArchiveEntry.new2(archive)
    private val buffer = ByteBuffer.allocateDirect(
        // SY -->
        BUFFER_SIZE,
        // SY <--
    )

    init {
        try {
            Archive.setCharset(archive, Charsets.UTF_8.name().toByteArray())
            Archive.writeSetFormatZip(archive)
            Archive.writeZipSetCompressionStore(archive)
            // SY -->
            val encryptInfo = encryptInfo?.invoke()
            if (encryptInfo != null) {
                Archive.writeSetOptions(archive, encryptInfo.encryptAlgo)
                Archive.writeSetPassphrase(archive, encryptInfo.decryptedPassword)
            }
            // SY <--
            Archive.writeOpenFd(archive, pfd.fd)
        } catch (e: ArchiveException) {
            close()
            throw e
        }
    }

    fun write(file: UniFile) {
        file.openFileDescriptor(context, "r").use {
            val fd = it.fileDescriptor
            ArchiveEntry.clear(entry)
            ArchiveEntry.setPathnameUtf8(entry, file.name)
            val stat = Os.fstat(fd)
            ArchiveEntry.setStat(entry, stat.toArchiveStat())
            checkArchive(Archive.writeHeader(archive, entry), "writeHeader")
            while (true) {
                buffer.clear()
                // P22-DL-D02: Os.read returning -1 (error) was treated as
                // data because buffer.position() was checked instead.
                val read = Os.read(fd, buffer)
                if (read < 0) throw java.io.IOException("Failed to read ${file.name} for archive")
                if (read == 0) break
                buffer.flip()
                val written = Archive.writeData(archive, buffer)
                if (written < 0 || written.toInt() != read) {
                    throw java.io.IOException(
                        "Archive writeData wrote $written of $read bytes for ${file.name}",
                    )
                }
            }
            checkArchive(Archive.writeFinishEntry(archive), "writeFinishEntry")
        }
    }

    // SY -->
    fun write(fileData: ByteArray, fileName: String) {
        ArchiveEntry.clear(entry)
        ArchiveEntry.setPathnameUtf8(entry, fileName)
        ArchiveEntry.setSize(entry, fileData.size.toLong())
        ArchiveEntry.setFiletype(entry, AE_IFREG)
        checkArchive(Archive.writeHeader(archive, entry), "writeHeader")

        var position = 0
        while (position < fileData.size) {
            val lengthToRead = minOf(BUFFER_SIZE, fileData.size - position)
            buffer.clear()
            buffer.put(fileData, position, lengthToRead)
            buffer.flip()
            val written = Archive.writeData(archive, buffer)
            if (written < 0 || written.toInt() != lengthToRead) {
                throw java.io.IOException(
                    "Archive writeData wrote $written of $lengthToRead bytes for $fileName",
                )
            }
            position += lengthToRead
        }
        checkArchive(Archive.writeFinishEntry(archive), "writeFinishEntry")
    }
    // SY <--

    // libarchive: ARCHIVE_OK = 0, ARCHIVE_WARN = -20 (tolerated),
    // ARCHIVE_FAILED = -25 / ARCHIVE_FATAL = -30 must not produce a
    // silently truncated CBZ that then replaces the page folder.
    private fun checkArchive(result: Int, operation: String) {
        if (result < -20) {
            throw java.io.IOException("Archive $operation failed with code $result")
        }
    }

    override fun close() {
        // SY -->
        // writeFree flushes the central directory and can fail (full disk,
        // dropped SAF); that failure must reach the caller, and the fd must
        // still be closed.
        try {
            ArchiveEntry.free(entry)
            Archive.writeFree(archive)
        } finally {
            pfd.close()
        }
        // SY <--
    }

    // SY -->
    companion object {
        private const val BUFFER_SIZE = 8192
    }
    // SY <--
}

private fun StructStat.toArchiveStat() = ArchiveEntry.StructStat().apply {
    stDev = st_dev
    stMode = st_mode
    stNlink = st_nlink.toInt()
    stUid = st_uid
    stGid = st_gid
    stRdev = st_rdev
    stSize = st_size
    stBlksize = st_blksize
    stBlocks = st_blocks
    stAtim = st_atime.toTimespec()
    stMtim = st_mtime.toTimespec()
    stCtim = st_ctime.toTimespec()
    stIno = st_ino
}

private fun Long.toTimespec() = ArchiveEntry.StructTimespec().also { it.tvSec = this }
