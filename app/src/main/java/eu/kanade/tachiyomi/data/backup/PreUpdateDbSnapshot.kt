package eu.kanade.tachiyomi.data.backup

import java.io.File
import java.io.FileOutputStream

/**
 * Raw copy of the database files taken before anything opens the database
 * on the first launch after an update (P10-101).
 *
 * The library backup in App.createPreUpdateBackup reads through the
 * repositories, so the first read is what runs the SQLDelight schema
 * migration: that snapshot was never pre-migration, and a migration that
 * failed or corrupted data left nothing to fall back to. This copy runs
 * before the dependency graph is injected, so no widget, sync or worker can
 * touch the driver first.
 */
object PreUpdateDbSnapshot {

    enum class Result {
        /** Not an update launch (fresh install, same version, or downgrade). */
        SKIPPED,

        CREATED,

        /** A snapshot for this version pair already exists; kept untouched. */
        ALREADY_EXISTS,

        NO_DATABASE,
        FAILED,
    }

    private val SIDECAR_SUFFIXES = listOf("-wal", "-shm", "-journal")
    private val SNAPSHOT_DIR = Regex("""\d+-to-\d+""")

    fun snapshot(
        databaseDir: File,
        snapshotRoot: File,
        oldVersion: Int,
        newVersion: Int,
        databaseNames: List<String> = listOf("tachiyomi.db", "tachiyomiEncrypted.db"),
        onError: (Exception) -> Unit = {},
    ): Result {
        if (oldVersion !in 1 until newVersion) return Result.SKIPPED

        val databases = databaseNames.map { File(databaseDir, it) }.filter { it.isFile }
        if (databases.isEmpty()) return Result.NO_DATABASE

        val destination = File(snapshotRoot, "$oldVersion-to-$newVersion")
        // A retry launch after a failed migration must not overwrite the
        // pristine copy with the already-migrated database.
        if (File(destination, COMPLETE_MARKER).isFile) return Result.ALREADY_EXISTS

        val temporary = File(snapshotRoot, ".tmp-$oldVersion-to-$newVersion-${System.nanoTime()}")
        return try {
            check(temporary.mkdirs()) { "Could not create $temporary" }
            databases.forEach { database ->
                copyWithSidecars(database, temporary)
            }
            File(temporary, COMPLETE_MARKER).writeText("$oldVersion-to-$newVersion\n")
            if (destination.exists()) destination.deleteRecursively()
            check(temporary.renameTo(destination)) { "Could not move snapshot into $destination" }
            prune(snapshotRoot, keep = destination)
            Result.CREATED
        } catch (e: Exception) {
            temporary.deleteRecursively()
            onError(e)
            Result.FAILED
        }
    }

    private fun copyWithSidecars(database: File, destinationDir: File) {
        copyFile(database, File(destinationDir, database.name))
        SIDECAR_SUFFIXES.forEach { suffix ->
            val sidecar = File(database.parentFile, database.name + suffix)
            if (sidecar.isFile) {
                copyFile(sidecar, File(destinationDir, sidecar.name))
            }
        }
    }

    private fun copyFile(source: File, destination: File) {
        source.inputStream().use { input ->
            FileOutputStream(destination).use { output ->
                input.copyTo(output)
                output.channel.force(true)
            }
        }
    }

    private fun prune(snapshotRoot: File, keep: File) {
        snapshotRoot.listFiles().orEmpty().forEach { entry ->
            if (entry == keep) return@forEach
            if (entry.isDirectory && (SNAPSHOT_DIR.matches(entry.name) || entry.name.startsWith(".tmp-"))) {
                entry.deleteRecursively()
            }
        }
    }

    private const val COMPLETE_MARKER = ".complete"
}
