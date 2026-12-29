package mihon.feature.migration.list.search

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.manga.model.Manga

class SmartSourceSearchEngine(extraSearchParams: String?) : BaseSmartSearchEngine<SManga>(extraSearchParams) {

    // SY -->
    private val extraParams = extraSearchParams
    // SY <--

    override fun getTitle(result: SManga) = result.title

    suspend fun regularSearch(source: Source, title: String): Manga? {
        return regularSearch(makeSearchAction(source), title).let {
            it?.toDomainManga(source.id)
        }
    }

    suspend fun deepSearch(source: Source, title: String): Manga? {
        return deepSearch(makeSearchAction(source), title).let {
            it?.toDomainManga(source.id)
        }
    }

    // SY -->

    /**
     * Smart migration search on one destination [source]: tries the exact
     * title, then alternative titles, suffix-stripped, truncated and core
     * keyword queries in order, stopping as soon as a confident match is
     * found. Candidates are scored against every known title; ambiguous
     * results come back as [SmartSearchResult.Doubtful] for the user to
     * pick from instead of being merged automatically.
     */
    suspend fun searchSmart(
        source: Source,
        knownTitles: List<String>,
        deep: Boolean,
        // Cover of the original entry and a loader for candidate covers.
        // When both are given, a candidate whose title is completely
        // different can still surface through a matching cover, as a
        // doubtful candidate for the user to pick, never as an auto pick.
        coverHash: Long? = null,
        candidateCoverHash: (suspend (Manga) -> Long?)? = null,
    ): SmartSearchResult {
        val basicQueries = SmartMigrationMatcher.queryVariants(knownTitles, deep = false)
        val deepQueries = SmartMigrationMatcher.queryVariants(knownTitles, deep = true)
            .filterNot { it in basicQueries }
        val candidates = linkedMapOf<String, Manga>()
        val scoreCache = HashMap<String, Double>()
        // Exact/alias/stripped queries first. Truncated and core-keyword
        // queries run immediately in deep mode, otherwise only as a
        // fallback when nothing plausible was found at all.
        for ((index, query) in (basicQueries + deepQueries).withIndex()) {
            if (!deep && index == basicQueries.size && candidates.isNotEmpty()) {
                val decision = SmartMigrationMatcher.classify(scoredCandidates(knownTitles, candidates.values, scoreCache))
                if (decision is SmartMigrationMatcher.Decision.Doubtful<*>) break
            }
            val builtQuery = if (!extraParams.isNullOrBlank()) "$query $extraParams" else query
            val results = try {
                withContext(Dispatchers.IO) {
                    source.getSearchManga(1, builtQuery, source.getFilterList()).mangas
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // P19-601: one failing variant (Error included) must not
                // lose the others or crash the migration search.
                continue
            }
            for (result in results) {
                candidates.putIfAbsent(result.url, result.toDomainManga(source.id))
            }
            val decision = SmartMigrationMatcher.classify(scoredCandidates(knownTitles, candidates.values, scoreCache))
            if (decision is SmartMigrationMatcher.Decision.Auto<*>) {
                @Suppress("UNCHECKED_CAST")
                val auto = decision as SmartMigrationMatcher.Decision.Auto<Manga>
                return SmartSearchResult.Auto(auto.item, auto.score)
            }
        }
        val scored = scoredCandidates(knownTitles, candidates.values, scoreCache)
        val withCovers = if (coverHash != null && candidateCoverHash != null &&
            SmartMigrationMatcher.classify(scored) !is SmartMigrationMatcher.Decision.Auto<*>
        ) {
            scoredWithCoverSimilarity(scored, coverHash, candidateCoverHash)
        } else {
            scored
        }
        return when (val decision = SmartMigrationMatcher.classify(withCovers)) {
            is SmartMigrationMatcher.Decision.Auto<*> -> {
                @Suppress("UNCHECKED_CAST")
                val auto = decision as SmartMigrationMatcher.Decision.Auto<Manga>
                SmartSearchResult.Auto(auto.item, auto.score)
            }
            is SmartMigrationMatcher.Decision.Doubtful<*> -> {
                @Suppress("UNCHECKED_CAST")
                val doubtful = decision as SmartMigrationMatcher.Decision.Doubtful<Manga>
                SmartSearchResult.Doubtful(doubtful.candidates)
            }
            SmartMigrationMatcher.Decision.NotFound -> SmartSearchResult.NotFound
        }
    }

    /**
     * Lifts candidate scores by cover similarity. Only the most
     * plausible candidates get their cover loaded (small, through the
     * image cache), a few at a time; a cover that fails to load simply
     * leaves the title score as it was.
     */
    private suspend fun scoredWithCoverSimilarity(
        scored: List<Pair<Manga, Double>>,
        coverHash: Long,
        candidateCoverHash: suspend (Manga) -> Long?,
    ): List<Pair<Manga, Double>> = coroutineScope {
        val toCheck = scored
            .filter { it.first.thumbnailUrl != null }
            .sortedByDescending { it.second }
            .take(MAX_COVER_CANDIDATES)
            .mapTo(mutableSetOf()) { it.first.url }
        val semaphore = Semaphore(4)
        scored.map { (candidate, titleScore) ->
            async {
                if (candidate.url !in toCheck) {
                    candidate to titleScore
                } else {
                    val candidateHash = try {
                        semaphore.withPermit { candidateCoverHash(candidate) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (candidateHash == null) {
                        candidate to titleScore
                    } else {
                        candidate to CoverSimilarity.combinedScore(
                            titleScore,
                            CoverSimilarity.similarity(coverHash, candidateHash),
                        )
                    }
                }
            }
        }.awaitAll()
    }

    private fun scoredCandidates(
        knownTitles: List<String>,
        candidates: Collection<Manga>,
        scoreCache: MutableMap<String, Double> = HashMap(),
    ): List<Pair<Manga, Double>> {
        // Scores are cumulative across query variants; cache per candidate (P23-PERF-04)
        return candidates.map { candidate ->
            val score = scoreCache.getOrPut(candidate.url) {
                (listOf(candidate.title) + candidate.altTitles)
                    .maxOf { SmartMigrationMatcher.score(knownTitles, it) }
            }
            candidate to score
        }
    }

    private companion object {
        const val MAX_COVER_CANDIDATES = 12
    }

    sealed interface SmartSearchResult {
        data class Auto(val manga: Manga, val score: Double) : SmartSearchResult
        data class Doubtful(val candidates: List<Pair<Manga, Double>>) : SmartSearchResult
        data object NotFound : SmartSearchResult
    }
    // SY <--

    // Sources aren't main-safe: their default implementations block on the network
    private fun makeSearchAction(source: Source): SearchAction<SManga> = { query ->
        withContext(Dispatchers.IO) { source.getSearchManga(1, query, source.getFilterList()).mangas }
    }
}
