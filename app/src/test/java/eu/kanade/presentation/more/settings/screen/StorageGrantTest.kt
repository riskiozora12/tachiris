package eu.kanade.presentation.more.settings.screen

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StorageGrantTest {

    private val tree =
        "content://com.android.externalstorage.documents/tree/67C6-17EA%3ATach%2Fautobackup"

    @Test
    fun `document form stored uri matches its tree grant`() {
        val stored = "$tree/document/67C6-17EA%3ATach%2Fautobackup"
        assertEquals(tree, storageTreeUriString(stored))
        assertTrue(storageGrantCovers(stored, tree))
        assertTrue(storageGrantCovers(tree, tree))
    }

    @Test
    fun `parent folder grant covers subfolder`() {
        val parent = "content://com.android.externalstorage.documents/tree/67C6-17EA%3ATach"
        assertTrue(storageGrantCovers(tree, parent))
    }

    @Test
    fun `unrelated grant does not cover`() {
        val other = "content://com.android.externalstorage.documents/tree/67C6-17EA%3AOther"
        assertFalse(storageGrantCovers(tree, other))
        assertFalse(storageGrantCovers(tree, "$tree-other"))
    }
}
