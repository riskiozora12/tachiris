package eu.kanade.tachiyomi.data.backup.create

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class BackupCreatorPruneTest {

    private val names = listOf(
        "eu.kanade.tachiyomi.sy.rust_2026-12-29_10-00-00.tachibk",
        "eu.kanade.tachiyomi.sy.rust_2026-12-28_10-00-00.tachibk",
        "eu.kanade.tachiyomi.sy.rust_2026-12-27_10-00-00.tachibk",
        "eu.kanade.tachiyomi.sy.rust_2026-12-26_10-00-00.tachibk",
        "eu.kanade.tachiyomi.sy.rust_2026-12-25_10-00-00.tachibk",
    )

    @Test
    fun `oldest beyond the retention limit is pruned`() {
        BackupCreator.autoBackupFilesToPrune(names, protectedNames = emptySet()) shouldBe
            listOf(names.last())
    }

    @Test
    fun `protected restore source is never pruned`() {
        // P12-102: the pre-restore snapshot must not delete the very file
        // that is about to be restored, even when it is the oldest.
        BackupCreator.autoBackupFilesToPrune(
            names,
            protectedNames = setOf(names.last()),
        ) shouldBe emptyList()
    }

    @Test
    fun `unprotected old files are still pruned next to a protected one`() {
        val withExtraOld = names + "eu.kanade.tachiyomi.sy.rust_2026-12-24_10-00-00.tachibk"
        BackupCreator.autoBackupFilesToPrune(
            withExtraOld,
            protectedNames = setOf(names.last()),
        ) shouldBe listOf("eu.kanade.tachiyomi.sy.rust_2026-12-24_10-00-00.tachibk")
    }

    @Test
    fun `protected name is extracted from file and SAF uris`() {
        val name = names.last()
        BackupCreator.protectedBackupName("file:///storage/emulated/0/backups/$name") shouldBe name
        BackupCreator.protectedBackupName(
            "content://com.android.externalstorage.documents/document/" +
                "primary%3Abackups%2F$name",
        ) shouldBe name
        BackupCreator.protectedBackupName(
            "content://com.android.externalstorage.documents/tree/primary%3Abackups/document/" +
                "primary%3Abackups%2F$name",
        ) shouldBe name
        BackupCreator.protectedBackupName("") shouldBe null
    }
}
