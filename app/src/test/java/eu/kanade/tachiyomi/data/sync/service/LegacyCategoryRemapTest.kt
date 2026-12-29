package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LegacyCategoryRemapTest {

    @Test
    fun `a category renamed on the other device keeps its manga assignment`() {
        val local = listOf(BackupCategory(name = "Baca", order = 0, uid = 7))
        val merged = listOf(BackupCategory(name = "Reading", order = 3, uid = 7))

        assertEquals(listOf(3L), remapCategoryOrders(listOf(0L), local.associateBy { it.order }, merged))
    }

    @Test
    fun `legacy categories without a uid still match by name`() {
        val local = listOf(BackupCategory(name = "Baca", order = 0, uid = 0))
        val merged = listOf(BackupCategory(name = "Baca", order = 2, uid = 0))

        assertEquals(listOf(2L), remapCategoryOrders(listOf(0L), local.associateBy { it.order }, merged))
    }

    @Test
    fun `a deleted category drops only its own assignment`() {
        val local = listOf(
            BackupCategory(name = "Gone", order = 0, uid = 7),
            BackupCategory(name = "Kept", order = 1, uid = 8),
        )
        val merged = listOf(BackupCategory(name = "Kept", order = 5, uid = 8))

        assertEquals(listOf(5L), remapCategoryOrders(listOf(0L, 1L, 99L), local.associateBy { it.order }, merged))
    }
}
