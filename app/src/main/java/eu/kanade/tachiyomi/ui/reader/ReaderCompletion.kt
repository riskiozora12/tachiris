package eu.kanade.tachiyomi.ui.reader

/**
 * SY-specific file
 *
 * A chapter is finished only when its last page was actually shown, not when
 * the reader merely landed on it while it was still loading or had failed.
 */
object ReaderCompletion {

    fun isLastPage(lastIndex: Int?, pageIndex: Int, hasExtraPage: Boolean): Boolean {
        if (lastIndex == null) return false
        return lastIndex == pageIndex || (hasExtraPage && lastIndex - 1 == pageIndex)
    }

    fun shouldMarkRead(isLastPage: Boolean, pageReady: Boolean): Boolean {
        return isLastPage && pageReady
    }
}
