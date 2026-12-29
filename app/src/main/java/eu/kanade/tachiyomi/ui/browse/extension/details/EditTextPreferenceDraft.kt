package eu.kanade.tachiyomi.ui.browse.extension.details

/**
 * SY-specific file
 * Which text an EditText preference dialog starts with.
 *
 * A draft saved across recreation belongs to exactly one preference key.
 * Restoring it into a different field would show (and on OK, save) one
 * field's value under another field's key.
 */
internal object EditTextPreferenceDraft {

    fun initialText(
        savedKey: String?,
        savedDraft: String?,
        preferenceKey: String?,
        currentText: String?,
    ): String? {
        if (preferenceKey == null || savedKey != preferenceKey) return currentText
        return savedDraft ?: currentText
    }
}
