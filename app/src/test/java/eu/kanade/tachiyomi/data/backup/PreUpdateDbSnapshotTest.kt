package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.PreUpdateDbSnapshot.Result
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class PreUpdateDbSnapshotTest {

    @TempDir
    lateinit var root: File

    private val databaseDir get() = File(root, "databases").apply { mkdirs() }
    private val snapshotRoot get() = File(root, "snapshots")

    private fun writeDatabase(name: String = "tachiyomi.db", content: String = "schema-56") {
        File(databaseDir, name).writeText(content)
        File(databaseDir, "$name-wal").writeText("wal-frames")
        File(databaseDir, "$name-shm").writeText("shm")
    }

    @Test
    fun `copies the database and its sidecars before migration`() {
        writeDatabase()

        val result = PreUpdateDbSnapshot.snapshot(databaseDir, snapshotRoot, oldVersion = 102, newVersion = 103)

        result shouldBe Result.CREATED
        val snapshot = File(snapshotRoot, "102-to-103")
        File(snapshot, "tachiyomi.db").readText() shouldBe "schema-56"
        File(snapshot, "tachiyomi.db-wal").readText() shouldBe "wal-frames"
        File(snapshot, "tachiyomi.db-shm").readText() shouldBe "shm"
    }

    @Test
    fun `a retry launch never overwrites the pristine copy`() {
        writeDatabase()
        PreUpdateDbSnapshot.snapshot(databaseDir, snapshotRoot, 102, 103) shouldBe Result.CREATED

        // The migration has run by the second launch; its result must not
        // replace the pre-migration snapshot.
        writeDatabase(content = "schema-57-migrated")
        val result = PreUpdateDbSnapshot.snapshot(databaseDir, snapshotRoot, 102, 103)

        result shouldBe Result.ALREADY_EXISTS
        File(snapshotRoot, "102-to-103/tachiyomi.db").readText() shouldBe "schema-56"
    }

    @Test
    fun `fresh install same version and downgrade are skipped`() {
        writeDatabase()

        PreUpdateDbSnapshot.snapshot(databaseDir, snapshotRoot, 0, 103) shouldBe Result.SKIPPED
        PreUpdateDbSnapshot.snapshot(databaseDir, snapshotRoot, 103, 103) shouldBe Result.SKIPPED
        PreUpdateDbSnapshot.snapshot(databaseDir, snapshotRoot, 104, 103) shouldBe Result.SKIPPED
        snapshotRoot.exists() shouldBe false
    }

    @Test
    fun `missing database is not an error`() {
        PreUpdateDbSnapshot.snapshot(databaseDir, snapshotRoot, 102, 103) shouldBe Result.NO_DATABASE
    }

    @Test
    fun `older snapshots are pruned and the encrypted database is copied too`() {
        writeDatabase()
        PreUpdateDbSnapshot.snapshot(databaseDir, snapshotRoot, 101, 102) shouldBe Result.CREATED

        writeDatabase(name = "tachiyomiEncrypted.db", content = "encrypted")
        PreUpdateDbSnapshot.snapshot(databaseDir, snapshotRoot, 102, 103) shouldBe Result.CREATED

        File(snapshotRoot, "101-to-102").exists() shouldBe false
        File(snapshotRoot, "102-to-103/tachiyomiEncrypted.db").readText() shouldBe "encrypted"
    }

    @Test
    fun `an unwritable snapshot root fails without throwing`() {
        writeDatabase()
        val fileAsRoot = File(root, "not-a-directory").apply { writeText("x") }
        var reported: Exception? = null

        val result = PreUpdateDbSnapshot.snapshot(databaseDir, fileAsRoot, 102, 103) { reported = it }

        result shouldBe Result.FAILED
        (reported != null) shouldBe true
    }
}
