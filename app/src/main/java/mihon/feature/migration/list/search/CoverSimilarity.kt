package mihon.feature.migration.list.search

/**
 * SY-specific file
 *
 * Perceptual cover similarity for smart migration. When a series is
 * listed under a completely different title on the destination source,
 * the title score alone discards it; a near-identical cover still
 * surfaces it as a candidate for the user to pick. Cover similarity
 * alone never auto-merges: its score contribution is capped below
 * [SmartMigrationMatcher.AUTO_THRESHOLD].
 */
object CoverSimilarity {

    /** At or above this hash similarity two covers count as the same artwork. */
    const val SIMILARITY_THRESHOLD = 0.90

    // A perfect cover match scores just below the auto threshold: strong
    // enough to be shown first, never enough to merge without the user.
    private const val COVER_SCORE_CAP = 0.84

    private const val GRID = 8

    /**
     * 64-bit average hash of a luminance image ([pixels] row-major,
     * values 0-255): downsampled to 8x8 cells, one bit per cell saying
     * whether it is brighter than the image mean. Robust to resizing
     * and re-encoding, which is how the same cover differs per source.
     */
    fun averageHash(pixels: IntArray, width: Int, height: Int): Long {
        require(width > 0 && height > 0 && pixels.size >= width * height) {
            "pixels must cover width*height"
        }
        val cells = DoubleArray(GRID * GRID)
        for (cellY in 0 until GRID) {
            val yStart = cellY * height / GRID
            val yEnd = maxOf(yStart + 1, (cellY + 1) * height / GRID)
            for (cellX in 0 until GRID) {
                val xStart = cellX * width / GRID
                val xEnd = maxOf(xStart + 1, (cellX + 1) * width / GRID)
                var sum = 0L
                var count = 0
                for (y in yStart until minOf(yEnd, height)) {
                    for (x in xStart until minOf(xEnd, width)) {
                        sum += pixels[y * width + x]
                        count++
                    }
                }
                cells[cellY * GRID + cellX] = if (count == 0) 0.0 else sum.toDouble() / count
            }
        }
        val mean = cells.average()
        var hash = 0L
        for (cell in cells) {
            hash = (hash shl 1) or if (cell > mean) 1L else 0L
        }
        return hash
    }

    /** Hash similarity in [0, 1]: 1 minus the fraction of differing bits. */
    fun similarity(first: Long, second: Long): Double {
        return 1.0 - (first xor second).countOneBits() / 64.0
    }

    /**
     * Title score lifted by a matching cover. Below
     * [SIMILARITY_THRESHOLD] the cover says nothing and the title score
     * stands; above it the score rises towards [COVER_SCORE_CAP] but
     * never reaches the auto threshold on cover alone, and never drops
     * below what the title already earned.
     */
    fun combinedScore(titleScore: Double, coverSimilarity: Double): Double {
        if (coverSimilarity < SIMILARITY_THRESHOLD) return titleScore
        val coverScore = SmartMigrationMatcher.DOUBTFUL_THRESHOLD +
            (coverSimilarity - SIMILARITY_THRESHOLD) / (1.0 - SIMILARITY_THRESHOLD) *
            (COVER_SCORE_CAP - SmartMigrationMatcher.DOUBTFUL_THRESHOLD)
        return maxOf(titleScore, coverScore.coerceAtMost(COVER_SCORE_CAP))
    }
}
