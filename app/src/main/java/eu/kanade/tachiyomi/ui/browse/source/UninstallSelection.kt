package eu.kanade.tachiyomi.ui.browse.source

/**
 * SY-specific file
 *
 * Sources are uninstalled by removing their extension, so an extension may
 * only go when every source it provides was selected. Removing it for one
 * selected source would silently delete the unselected ones too.
 */
object UninstallSelection {

    data class Result<T>(val toUninstall: List<T>, val skipped: List<T>)

    fun <T> select(
        extensions: List<T>,
        sourceIdsOf: (T) -> Collection<Long>,
        selectedSourceIds: Set<Long>,
    ): Result<T> {
        val (full, partial) = extensions.partition { extension ->
            val ids = sourceIdsOf(extension)
            ids.isNotEmpty() && ids.all { it in selectedSourceIds }
        }
        return Result(full, partial)
    }
}
