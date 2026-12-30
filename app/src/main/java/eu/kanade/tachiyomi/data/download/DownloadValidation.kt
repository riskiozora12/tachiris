package eu.kanade.tachiyomi.data.download

import java.security.MessageDigest

/**
 * SY-specific file
 *
 * Pure decisions for whether downloaded pages on disk can be trusted. Existence
 * of a file is never enough: a finished chapter carries a manifest of its page
 * names and sizes, and a partial page may only be resumed for the exact
 * representation (original or a data-saver variant) it was started from.
 */
object DownloadValidation {

    const val MANIFEST_FILE = "download-manifest.txt"
    const val PAGE_IDENTITY_FILE = "page-identities.txt"

    private const val MANIFEST_HEADER = "tachirust-download-manifest-v1"

    data class PageFile(val name: String, val size: Long)

    fun encodeManifest(pages: List<PageFile>): String {
        val sorted = pages.sortedBy { it.name }
        return buildString {
            appendLine(MANIFEST_HEADER)
            appendLine("pages=${sorted.size}")
            sorted.forEach { appendLine("${it.name}\t${it.size}") }
        }
    }

    fun parseManifest(text: String): List<PageFile>? {
        val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.size < 2 || lines[0] != MANIFEST_HEADER) return null
        val count = lines[1].removePrefix("pages=").toIntOrNull() ?: return null
        if (count <= 0 || lines.size != count + 2) return null
        val pages = lines.drop(2).map { line ->
            val parts = line.split('\t')
            if (parts.size != 2) return null
            val size = parts[1].toLongOrNull() ?: return null
            if (parts[0].isBlank() || size <= 0) return null
            PageFile(parts[0], size)
        }
        if (pages.map { it.name }.distinct().size != pages.size) return null
        return pages
    }

    /** Exact match: every manifest page present with the recorded size, nothing extra. */
    fun validateAgainstManifest(actual: List<PageFile>, manifest: List<PageFile>): Boolean {
        if (manifest.isEmpty()) return false
        val actualByName = actual.associateBy { it.name }
        if (actualByName.size != actual.size) return false
        return actualByName.keys == manifest.mapTo(HashSet()) { it.name } &&
            manifest.all { actualByName[it.name]?.size == it.size }
    }

    /**
     * Structural check for downloads made before manifests existed: page numbers
     * form a contiguous 1..n run with no gaps or duplicates and no empty page.
     * A contiguous prefix of a longer chapter still passes, so callers that know
     * the real page count must pass [expectedCount].
     */
    fun validateStructural(actual: List<PageFile>, expectedCount: Int? = null): Boolean {
        if (actual.isEmpty() || actual.any { it.size <= 0 }) return false
        val numbers = actual.map { pageNumberOf(it.name) ?: return false }
        if (numbers.distinct().size != numbers.size) return false
        val sorted = numbers.sorted()
        if (sorted != (1..sorted.size).toList()) return false
        return expectedCount == null || sorted.size == expectedCount
    }

    fun pageNumberOf(fileName: String): Int? {
        val base = fileName.substringBeforeLast('.', fileName)
        val digits = base.substringBefore("__")
        if (digits.isEmpty() || !digits.all { it.isDigit() }) return null
        return digits.toIntOrNull()?.takeIf { it > 0 }
    }

    /**
     * Trailer check so a truncated body with a valid header is not a finished
     * page. Formats without a reliable trailer pass on size alone.
     */
    fun isCompleteImage(fileName: String, head: ByteArray, tail: ByteArray, size: Long): Boolean {
        if (size <= 0 || head.isEmpty() || tail.isEmpty()) return false
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" ->
                head.size >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() &&
                    // Some encoders append trailing bytes after EOI.
                    (0 until tail.size - 1).any {
                        tail[it] == 0xFF.toByte() && tail[it + 1] == 0xD9.toByte()
                    }
            "png" ->
                head.size >= 8 &&
                    head.copyOfRange(0, 8).contentEquals(
                        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
                    ) &&
                    tail.size >= 8 &&
                    tail.copyOfRange(tail.size - 8, tail.size - 4)
                        .contentEquals(byteArrayOf(0x49, 0x45, 0x4E, 0x44)) // IEND
            "gif" ->
                head.size >= 6 && String(head, 0, 6, Charsets.US_ASCII) in listOf("GIF87a", "GIF89a") &&
                    tail[tail.size - 1] == 0x3B.toByte()
            "webp" -> {
                if (head.size < 12) {
                    false
                } else {
                    val riffSize = (head[4].toLong() and 0xFF) or
                        ((head[5].toLong() and 0xFF) shl 8) or
                        ((head[6].toLong() and 0xFF) shl 16) or
                        ((head[7].toLong() and 0xFF) shl 24)
                    String(head, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                        String(head, 8, 4, Charsets.US_ASCII) == "WEBP" &&
                        riffSize + 8 == size
                }
            }
            else -> true
        }
    }

    /** Identity of the exact bytes a page download represents, data-saver variant included. */
    fun resumeIdentity(effectiveUrl: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(effectiveUrl.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun shouldResume(existingIdentity: String?, newIdentity: String, existingLength: Long): Boolean {
        return existingLength > 0 && existingIdentity != null && existingIdentity == newIdentity
    }

    fun encodePageIdentities(identities: List<String>): String {
        return identities.mapIndexed { index, identity -> "${index + 1}\t$identity" }.joinToString("\n")
    }

    fun parsePageIdentities(text: String): Map<Int, String> {
        return text.lineSequence().mapNotNull { line ->
            val parts = line.split('\t')
            val index = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
            val identity = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            index to identity
        }.toMap()
    }

    /**
     * Page numbers (1-based) whose stored bytes no longer match the current page
     * list, because the source reordered/replaced pages or the representation
     * changed. Pages beyond the current list are stale too.
     */
    fun stalePageNumbers(stored: Map<Int, String>, currentIdentities: List<String>): Set<Int> {
        return stored.entries
            .filter { (pageNumber, identity) ->
                currentIdentities.getOrNull(pageNumber - 1) != identity
            }
            .mapTo(HashSet()) { it.key }
    }
}
