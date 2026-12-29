package eu.kanade.tachiyomi.data.download

/**
 * SY-specific file
 */

/**
 * Throws unless [actual] holds exactly the [expected] entries with their full
 * sizes. A chapter archive is only trusted once it has been reopened and
 * checked this way, because the downloaded pages are deleted right after.
 */
internal fun verifyCbzEntries(expected: Map<String, Long>, actual: List<Pair<String, Long>>) {
    check(expected.isNotEmpty()) { "No pages to archive" }
    val actualByName = actual.toMap()
    check(actual.size == actualByName.size) { "Archive has duplicate entries" }
    check(actualByName == expected) {
        val missing = expected.keys - actualByName.keys
        val extra = actualByName.keys - expected.keys
        val truncated = expected.keys.intersect(actualByName.keys)
            .filter { expected[it] != actualByName[it] }
        "Archive verification failed (missing=$missing, extra=$extra, wrongSize=$truncated)"
    }
}
