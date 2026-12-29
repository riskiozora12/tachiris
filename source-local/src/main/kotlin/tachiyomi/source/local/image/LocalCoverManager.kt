package tachiyomi.source.local.image

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.util.storage.CbzCrypto
import eu.kanade.tachiyomi.util.storage.DiskUtil
import mihon.core.archive.ArchiveLimitExceededException
import mihon.core.archive.ArchiveLimits
import mihon.core.archive.ZipWriter
import mihon.core.archive.copyToLimited
import mihon.core.archive.readBytesLimited
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.InputStream

private const val DEFAULT_COVER_NAME = "cover.jpg"

// SY -->
private const val COVER_ARCHIVE_NAME = "cover.cbi"
// SY <--

@Inject
@SingleIn(AppScope::class)
class LocalCoverManager(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
    // SY -->
    private val cbzCrypto: CbzCrypto,
    // SY <--
) {

    fun find(mangaUrl: String): UniFile? {
        // PERF-17-02: direct lookup of known cover names before listing the folder
        fileSystem.getMangaDirectory(mangaUrl)?.let { dir ->
            for (name in listOf("cover.jpg", "cover.jpeg", "cover.png", "cover.webp", "cover.gif", COVER_ARCHIVE_NAME)) {
                dir.findFile(name)?.takeIf { it.isFile }?.let { return it }
            }
        }
        return fileSystem.getFilesInMangaDirectory(mangaUrl)
            // Get all file whose names start with "cover"
            .filter { it.isFile && it.nameWithoutExtension.equals("cover", ignoreCase = true) }
            // Get the first actual image
            .firstOrNull {
                ImageUtil.isImage(it.name) { it.openInputStream() } || /* SY --> */it.name == COVER_ARCHIVE_NAME/* SY <-- */
            }
    }

    // P26-804: remove an edited local cover so the default can return.
    fun delete(mangaUrl: String): Boolean = find(mangaUrl)?.delete() == true

    fun update(
        manga: SManga,
        inputStream: InputStream,
        // SY -->
        encrypted: Boolean = false,
        // SY <--
    ): UniFile? {
        val directory = fileSystem.getMangaDirectory(manga.url)
        if (directory == null) {
            inputStream.close()
            return null
        }

        // SY -->
        var targetFile = find(manga.url)
        // SY <--
        if (targetFile == null) {
            // SY -->
            targetFile = if (encrypted) {
                directory.createFile(COVER_ARCHIVE_NAME)
            } else {
                directory.createFile(DEFAULT_COVER_NAME)
            }
            // SY <--
        }

        // SY -->
        targetFile!!
        // SY <--

        // Write to a temp file first; a failure must not truncate the old cover (P23-CBZ-12)
        val tempFile = directory.createFile(targetFile.name + ".tmp") ?: targetFile
        inputStream.use { input ->
            // SY -->
            // A4C2-02: a cover entry is copied automatically, so cap it and
            // remove the partial file instead of leaving a bomb as cover.jpg.
            try {
                if (encrypted) {
                    ZipWriter(
                        context,
                        targetFile,
                        encryptInfo = {
                            ZipWriter.EncryptInfo(
                                cbzCrypto.getPreferredEncryptionAlgo(),
                                cbzCrypto.getDecryptedPasswordCbz(),
                            )
                        },
                    ).use { writer ->
                        writer.write(
                            inputStream.readBytesLimited(ArchiveLimits.MAX_COVER_BYTES, DEFAULT_COVER_NAME),
                            DEFAULT_COVER_NAME,
                        )
                    }
                    DiskUtil.createNoMediaFile(directory, context)

                    manga.thumbnail_url = targetFile.uri.toString()
                    return targetFile
                } else {
                    targetFile.openOutputStream().use { output ->
                        input.copyToLimited(output, ArchiveLimits.MAX_COVER_BYTES, DEFAULT_COVER_NAME)
                    }
                    DiskUtil.createNoMediaFile(directory, context)
                    manga.thumbnail_url = targetFile.uri.toString()
                    return targetFile
                }
            } catch (_: ArchiveLimitExceededException) {
                targetFile.delete()
                return null
            }
            // SY <--
        }
    }

    private fun replaceWithTemp(directory: UniFile, tempFile: UniFile, targetFile: UniFile): UniFile {
        if (tempFile === targetFile) return targetFile
        val targetName = targetFile.name ?: return tempFile
        targetFile.delete()
        return if (tempFile.renameTo(targetName)) {
            directory.findFile(targetName) ?: tempFile
        } else {
            tempFile
        }
    }
}
