package eu.kanade.tachiyomi.ui.browse.extension.details

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * API13-01: a saved EditText draft belongs to exactly one preference key; it
 * must never seed another field (username draft landing in password).
 */
class EditTextPreferenceDraftTest {

    @Test
    fun `draft for the same key is restored across recreation`() {
        assertEquals(
            "typed-user",
            EditTextPreferenceDraft.initialText(
                savedKey = "username",
                savedDraft = "typed-user",
                preferenceKey = "username",
                currentText = "old-user",
            ),
        )
    }

    @Test
    fun `draft from another key never seeds this field`() {
        assertEquals(
            "old-pass",
            EditTextPreferenceDraft.initialText(
                savedKey = "username",
                savedDraft = "typed-user",
                preferenceKey = "password",
                currentText = "old-pass",
            ),
        )
    }

    @Test
    fun `no saved draft shows the current value`() {
        assertEquals(
            "current",
            EditTextPreferenceDraft.initialText(
                savedKey = null,
                savedDraft = null,
                preferenceKey = "username",
                currentText = "current",
            ),
        )
        assertNull(
            EditTextPreferenceDraft.initialText(
                savedKey = null,
                savedDraft = null,
                preferenceKey = "username",
                currentText = null,
            ),
        )
    }

    @Test
    fun `cleared draft for the same key stays empty instead of reviving the value`() {
        assertEquals(
            "",
            EditTextPreferenceDraft.initialText(
                savedKey = "username",
                savedDraft = "",
                preferenceKey = "username",
                currentText = "old-user",
            ),
        )
    }

    @Test
    fun `keyless preferences never restore a draft`() {
        assertEquals(
            "current",
            EditTextPreferenceDraft.initialText(
                savedKey = null,
                savedDraft = "typed",
                preferenceKey = null,
                currentText = "current",
            ),
        )
        assertEquals(
            "current",
            EditTextPreferenceDraft.initialText(
                savedKey = "username",
                savedDraft = "typed",
                preferenceKey = null,
                currentText = "current",
            ),
        )
    }
}
