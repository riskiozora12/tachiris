package mihon.feature.migration.list.search

import kotlinx.coroutines.CancellationException
import java.text.Normalizer
import java.util.Locale

/**
 * SY-specific file
 *
 * Pure title matching for smart migration: query variants to try in order,
 * a normalized similarity score, and the auto/doubtful/not-found decision.
 * Kept free of Android and source types so it can be unit tested directly.
 */
object SmartMigrationMatcher {

    /** At or above this score (with a clear margin) a candidate is picked automatically. */
    const val AUTO_THRESHOLD = 0.85

    /** At or above this score a candidate is shown to the user instead of being discarded. */
    const val DOUBTFUL_THRESHOLD = 0.55

    private const val AUTO_MARGIN = 0.04
    private const val MAX_DOUBTFUL_CANDIDATES = 5
    private const val MAX_QUERIES = 12
    private const val MAX_ALT_TITLES = 5

    // A match that only holds after stripping season/part/bracket suffixes is
    // very likely the same series, but never treated as a certain exact match.
    private const val STRIPPED_MATCH_CAP = 0.92

    // Same base title but a different season/part/volume or bracket edition
    // ("Season 2" vs "Season 3", "(Novel)" vs "(Manhwa)") is a different
    // entry: show it to the user, never auto-merge it.
    private const val DISCRIMINATOR_MISMATCH_CAP = 0.80

    // One title fully containing the other ("Solo Leveling" inside
    // "Solo Leveling Ragnarok") is related, not identical: doubtful, not auto.
    private const val CONTAINMENT_FLOOR = 0.72

    private val stopWords = setOf(
        "the", "a", "an", "of", "to", "in", "on", "at", "and", "or",
        "dan", "di", "ke", "dari", "yang", "untuk", "dengan",
    )

    private val bracketedRegex = Regex("""[\(\[\{<]([^\)\]\}>]*)[\)\]\}>]""")
    private val discriminatorRegex = Regex(
        """(?i)\b(season|musim|part|bagian|volume|vol|cour)\s*(\d+)""",
    )
    private val suffixRegex = Regex(
        """(?i)[\s\-–—:]+(season|musim|part|bagian|volume|vol|chapter|bab|episode|cour)\s*\d*\s*$""",
    )
    private val nonWordRegex = Regex("""[^\p{L}\p{N}]+""")
    private val combiningMarksRegex = Regex("""\p{Mn}+""")

    /** Lowercase, strip accents and punctuation, collapse whitespace. */
    fun normalizeTitle(title: String): String {
        val decomposed = Normalizer.normalize(title, Normalizer.Form.NFD)
        return decomposed
            .replace(combiningMarksRegex, "")
            .lowercase(Locale.ROOT)
            .replace(nonWordRegex, " ")
            .trim()
            .replace(Regex(" +"), " ")
    }

    /** Remove bracketed parts and trailing season/part/volume/chapter suffixes. */
    fun stripTitleSuffixes(title: String): String {
        var result = title.replace(bracketedRegex, " ").trim()
        while (true) {
            val stripped = result.replace(suffixRegex, "").trim().trimEnd('-', '–', '—', ':', ' ')
            if (stripped == result || stripped.isEmpty()) break
            result = stripped
        }
        return result.replace(Regex(" +"), " ").trim()
    }

    /**
     * Search queries to try in order for a manga whose known titles are
     * [knownTitles] (primary title first, then alternative/alias titles).
     * Exact titles first, then suffix-stripped titles; with [deep] also
     * progressively truncated titles and core keywords. Stops are the
     * caller's job: try in order and stop once a confident match appears.
     */
    fun queryVariants(knownTitles: List<String>, deep: Boolean): List<String> {
        val titles = knownTitles.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (titles.isEmpty()) return emptyList()
        val primary = titles.first()
        val altTitles = titles.drop(1).take(MAX_ALT_TITLES)

        val queries = mutableListOf<String>()
        queries += primary
        queries += altTitles
        queries += stripTitleSuffixes(primary)
        queries += altTitles.map { stripTitleSuffixes(it) }

        if (deep) {
            val strippedPrimary = stripTitleSuffixes(primary)
            var words = strippedPrimary.split(" ").filter { it.isNotBlank() }
            // Truncate word by word, keeping at least two words.
            while (words.size > 2) {
                words = words.dropLast(1)
                queries += words.joinToString(" ")
            }
            val coreWords = strippedPrimary.split(" ")
                .filter { it.length >= 3 && normalizeTitle(it) !in stopWords }
            if (coreWords.isNotEmpty()) {
                val longestTwo = coreWords.sortedByDescending { it.length }.take(2).toSet()
                queries += coreWords.filter { it in longestTwo }.joinToString(" ")
                queries += coreWords.maxByOrNull { it.length }.orEmpty()
            }
        }

        val seen = mutableSetOf<String>()
        return queries
            .map { it.trim() }
            .filter { it.isNotEmpty() && seen.add(normalizeTitle(it)) }
            .take(MAX_QUERIES)
    }

    /**
     * Similarity in [0, 1] between a candidate title and any of the manga's
     * known titles (primary + aliases), ignoring case and punctuation.
     */
    fun score(knownTitles: List<String>, candidateTitle: String): Double {
        val candidateForms = titleForms(candidateTitle)
        if (candidateForms.isEmpty()) return 0.0
        var best = 0.0
        val candidateNormalized = normalizeTitle(candidateTitle)
        for (known in knownTitles) {
            val exactTitles = normalizeTitle(known) == candidateNormalized
            val discriminatorMismatch = !exactTitles && hasDiscriminatorMismatch(known, candidateTitle)
            for ((knownForm, knownStripped) in titleForms(known)) {
                for ((candidateForm, candidateStripped) in candidateForms) {
                    var similarity = similarity(knownForm, candidateForm)
                    if ((knownStripped || candidateStripped) && !exactTitles) {
                        similarity = minOf(similarity, STRIPPED_MATCH_CAP)
                    }
                    if (discriminatorMismatch) {
                        similarity = minOf(similarity, DISCRIMINATOR_MISMATCH_CAP)
                    }
                    if (similarity > best) best = similarity
                }
            }
        }
        return best
    }

    /**
     * True when both titles name a season/part/volume with different numbers,
     * or their bracketed edition markers differ. One side simply omitting the
     * season is not a mismatch (sources often drop it).
     */
    private fun hasDiscriminatorMismatch(known: String, candidate: String): Boolean {
        fun discriminators(title: String): Map<String, Int> =
            discriminatorRegex.findAll(title).associate { match ->
                val kind = when (match.groupValues[1].lowercase(Locale.ROOT)) {
                    "musim" -> "season"
                    "bagian" -> "part"
                    "vol" -> "volume"
                    else -> match.groupValues[1].lowercase(Locale.ROOT)
                }
                kind to match.groupValues[2].toInt()
            }
        val knownDiscriminators = discriminators(known)
        val candidateDiscriminators = discriminators(candidate)
        val numberMismatch = knownDiscriminators.any { (kind, number) ->
            candidateDiscriminators[kind]?.let { it != number } == true
        }
        if (numberMismatch) return true

        fun brackets(title: String): Set<String> =
            bracketedRegex.findAll(title)
                .map { normalizeTitle(it.groupValues[1]) }
                .filter { it.isNotEmpty() }
                .toSet()
        return brackets(known) != brackets(candidate)
    }

    /** Normalized form paired with whether suffix stripping produced it. */
    private fun titleForms(title: String): List<Pair<String, Boolean>> {
        val normalized = normalizeTitle(title)
        if (normalized.isEmpty()) return emptyList()
        val stripped = normalizeTitle(stripTitleSuffixes(title))
        return if (stripped.isEmpty() || stripped == normalized) {
            listOf(normalized to false)
        } else {
            listOf(normalized to false, stripped to true)
        }
    }

    private fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val levenshtein = 1.0 - levenshteinDistance(a, b).toDouble() / maxOf(a.length, b.length)
        val aTokens = a.split(" ").toSet()
        val bTokens = b.split(" ").toSet()
        val dice = 2.0 * aTokens.intersect(bTokens).size / (aTokens.size + bTokens.size)
        var result = 0.6 * levenshtein + 0.4 * dice
        val smaller = if (aTokens.size <= bTokens.size) aTokens else bTokens
        val larger = if (aTokens.size <= bTokens.size) bTokens else aTokens
        if (smaller.size >= 2 && larger.containsAll(smaller)) {
            result = maxOf(result, CONTAINMENT_FLOOR)
        }
        return result.coerceIn(0.0, 1.0)
    }

    private fun levenshteinDistance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    /**
     * Decide from scored candidates. Auto only when the best candidate is
     * strong and clearly ahead of the runner-up; anything plausible but
     * ambiguous is doubtful and must be picked by the user, never merged
     * automatically.
     */
    fun <T> classify(scored: List<Pair<T, Double>>): Decision<T> {
        val sorted = scored
            .filter { it.second >= DOUBTFUL_THRESHOLD }
            .sortedByDescending { it.second }
        val best = sorted.firstOrNull() ?: return Decision.NotFound
        val runnerUp = sorted.getOrNull(1)
        val clearMargin = runnerUp == null || best.second - runnerUp.second >= AUTO_MARGIN
        return if (best.second >= AUTO_THRESHOLD && clearMargin) {
            Decision.Auto(best.first, best.second)
        } else {
            Decision.Doubtful(sorted.take(MAX_DOUBTFUL_CANDIDATES))
        }
    }

    sealed interface Decision<out T> {
        data class Auto<T>(val item: T, val score: Double) : Decision<T>
        data class Doubtful<T>(val candidates: List<Pair<T, Double>>) : Decision<T>
        data object NotFound : Decision<Nothing>
    }
}

/** Outcome of one item in a migration batch. */
data class MigrationBatchOutcome<T>(
    val item: T,
    val success: Boolean,
    val error: Throwable? = null,
)

/**
 * Run [action] for every item in order. A failure on one item is recorded
 * and the batch continues with the next item; only cancellation stops it.
 * [onProgress] is called after each item with (finished, total).
 */
suspend fun <T> runMigrationBatch(
    items: List<T>,
    onProgress: (finished: Int, total: Int) -> Unit = { _, _ -> },
    action: suspend (T) -> Boolean,
): List<MigrationBatchOutcome<T>> {
    val outcomes = mutableListOf<MigrationBatchOutcome<T>>()
    items.forEachIndexed { index, item ->
        val outcome = try {
            MigrationBatchOutcome(item, success = action(item))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            MigrationBatchOutcome(item, success = false, error = e)
        }
        outcomes += outcome
        onProgress(index + 1, items.size)
    }
    return outcomes
}
