package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import okio.gzip
import okio.Source
import okio.Timeout
import okio.source
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import java.io.IOException

@Inject
class BackupDecoder(
    private val context: Context,
    private val parser: ProtoBuf,
) {
    // SY -->
    /** Whether [uri] is a password-encrypted backup (see [BackupEncryption]). */
    fun isEncrypted(uri: Uri): Boolean {
        return context.contentResolver.openInputStream(uri)?.use { inputStream ->
            BackupEncryption.isEncrypted(inputStream)
        } ?: false
    }
    // SY <--

    /**
     * Decode everything but the entries of a potentially-gzipped backup, counting the entries without decoding them.
     */
    fun decodeMetadata(uri: Uri, /* SY --> */ password: CharArray? = null /* SY <-- */): Metadata {
        // P20-PERF-04: reuse validator's metadata pass (same uri+size, short TTL, consumed once)
        takeCachedMetadata(uri)?.let { return it }
        return read(uri, /* SY --> */ password /* SY <-- */) { reader ->
            orInvalid {
                var entryCount = 0
                while (reader.nextEntry()) {
                    reader.skipEntry()
                    entryCount++
                }
                var metadataError: String? = null
                val metadata = runCatching { reader.readMetadata() }.getOrElse {
                    // A metadata field this build can't decode must not
                    // block restoring entries, but it must not be silent:
                    // categories/preferences in it are being dropped.
                    metadataError = it.message
                    Backup()
                }
                Metadata(entryCount, metadata, metadataError)
            }
        }
    }

    /**
     * Like [decodeMetadata], but hands each entry to [onEntry] decoded as [entry], which can declare only the fields
     * it needs so the rest are skipped.
     */
    fun <T> decodeMetadata(
        uri: Uri,
        entry: DeserializationStrategy<T>,
        // SY -->
        password: CharArray? = null,
        // SY <--
        onEntry: (T) -> Unit,
    ): Metadata {
        val metadata = read(uri, /* SY --> */ password /* SY <-- */) { reader ->
            var entryCount = 0
            while (orInvalid { reader.nextEntry() }) {
                onEntry(orInvalid { reader.readEntry(entry) })
                entryCount++
            }
            Metadata(entryCount, orInvalid { reader.readMetadata() })
        }
        cacheMetadata(uri, metadata)
        return metadata
    }

    private fun fileSize(uri: Uri): Long? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else null
        }
    }.getOrNull()

    private fun cacheMetadata(uri: Uri, metadata: Metadata) {
        synchronized(metadataCacheLock) {
            cachedMetadata = CachedMetadata(uri.toString(), fileSize(uri), System.currentTimeMillis(), metadata)
        }
    }

    private fun takeCachedMetadata(uri: Uri): Metadata? = synchronized(metadataCacheLock) {
        val cached = cachedMetadata ?: return null
        val fresh = System.currentTimeMillis() - cached.atMs < 10 * 60_000L
        if (fresh && cached.uri == uri.toString() && cached.size == fileSize(uri)) {
            cachedMetadata = null
            cached.metadata
        } else {
            if (!fresh) cachedMetadata = null
            null
        }
    }

    private data class CachedMetadata(val uri: String, val size: Long?, val atMs: Long, val metadata: Metadata)

    /**
     * Decode the entries of a potentially-gzipped backup one at a time.
     */
    fun decodeEntries(uri: Uri, /* SY --> */ password: CharArray? = null /* SY <-- */): Flow<BackupManga> = flow {
        read(uri, /* SY --> */ password /* SY <-- */) { reader ->
            while (orInvalid { reader.nextEntry() }) {
                emit(orInvalid { reader.readEntry() })
            }
        }
    }

    private inline fun <T> read(
        uri: Uri,
        // SY -->
        password: CharArray?,
        // SY <--
        block: (BackupReader) -> T,
    ): T {
        return context.contentResolver.openInputStream(uri)!!.use { inputStream ->
            // SY -->
            // A password-encrypted backup wraps the usual gzip backup;
            // unwrap it first. Without a password this fails before any
            // data is read, and a wrong password fails on the GCM tag
            // when the stream is drained below, still before the caller
            // applies anything.
            val marked = inputStream.marked()
            val plainInput = if (marked.peekEncrypted()) {
                if (password == null || password.isEmpty()) {
                    throw EncryptedBackupException(
                        context.stringResource(SYMR.strings.backup_encrypted_password_required),
                    )
                }
                BackupEncryption.decryptingInputStream(marked, password)
            } else {
                marked
            }
            // SY <--
            val source = plainInput.source().buffer()

            val peeked = source.peek().apply {
                require(2)
            }
            val id1id2 = peeked.readShort()
            val backupSource: BufferedSource = when (id1id2.toInt()) {
                0x1f8b -> source.gzip().buffer() // 0x1f8b is gzip magic bytes
                MAGIC_JSON_SIGNATURE1, MAGIC_JSON_SIGNATURE2, MAGIC_JSON_SIGNATURE3 -> {
                    throw IOException(context.stringResource(MR.strings.invalid_backup_file_json))
                }
                else -> source
            }

            backupSource.limiting(MAX_DECOMPRESSED_BYTES).buffer().use { buffered ->
                val result = block(BackupReader(buffered, parser))
                // SY -->
                // Drain whatever is left so an encrypted backup's GCM
                // tag is verified before the result is trusted. A wrong
                // password surfaces here as WrongBackupPasswordException.
                val sink = Buffer()
                while (buffered.read(sink, 8192) != -1L) {
                    sink.clear()
                }
                // SY <--
                result
            }
        }
    }

    // Only around reading, so the JSON error above and anything thrown downstream of emit keep their own messages
    private inline fun <T> orInvalid(block: () -> T): T {
        return try {
            block()
        } catch (e: IOException) {
            // SY -->
            // A wrong password is an honest, specific error, not a
            // generic "corrupted backup"
            if (e is WrongBackupPasswordException || e is EncryptedBackupException) throw e
            // SY <--
            throw IOException(context.stringResource(MR.strings.invalid_backup_file_unknown), e)
        }
    }

    data class Metadata(
        val entryCount: Int,
        val backup: Backup,
        val metadataError: String? = null,
    )

    companion object {
        private val metadataCacheLock = Any()

        @Volatile private var cachedMetadata: CachedMetadata? = null
        private const val MAX_DECOMPRESSED_BYTES = 512L * 1024 * 1024
        private const val MAGIC_JSON_SIGNATURE1 = 0x7b7d // `{}`
        private const val MAGIC_JSON_SIGNATURE2 = 0x7b22 // `{"`
        private const val MAGIC_JSON_SIGNATURE3 = 0x7b0a // `{\n`
    }
}

// SY -->

/**
 * Peeks at the encryption magic without consuming the stream. Streams
 * from the content resolver do not reliably support mark/reset, so the
 * peeked bytes are replayed in front of the rest of the stream.
 */
private class MarkedInputStream(private val input: java.io.InputStream) : java.io.InputStream() {
    private var replay: ByteArray? = null
    private var replayOffset = 0

    fun peekEncrypted(): Boolean {
        val head = ByteArray(64)
        var read = 0
        while (read < head.size) {
            val count = input.read(head, read, head.size - read)
            if (count < 0) break
            read += count
        }
        replay = head.copyOf(read)
        return BackupEncryption.isEncrypted(java.io.ByteArrayInputStream(replay))
    }

    override fun read(): Int {
        val replayBytes = replay
        if (replayBytes != null && replayOffset < replayBytes.size) {
            return replayBytes[replayOffset++].toInt() and 0xff
        }
        return input.read()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val replayBytes = replay
        if (replayBytes != null && replayOffset < replayBytes.size) {
            val count = minOf(length, replayBytes.size - replayOffset)
            replayBytes.copyInto(buffer, offset, replayOffset, replayOffset + count)
            replayOffset += count
            return count
        }
        return input.read(buffer, offset, length)
    }

    override fun close() = input.close()
}

private fun java.io.InputStream.marked(): MarkedInputStream = MarkedInputStream(this)
// SY <--


/** Fails once more than [limit] bytes have been read (gzip bomb guard). */
private fun BufferedSource.limiting(limit: Long): Source {
    val upstream = this
    return object : Source {
        private var total = 0L
        override fun read(sink: Buffer, byteCount: Long): Long {
            val read = upstream.read(sink, byteCount)
            if (read > 0) {
                total += read
                if (total > limit) throw IOException("Backup too large")
            }
            return read
        }
        override fun timeout(): Timeout = upstream.timeout()
        override fun close() = upstream.close()
    }
}
