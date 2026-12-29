package tachiyomi.data.updates

import app.cash.sqldelight.Query
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.db.SqlDriver
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.data.Database
import tachiyomi.data.UpdatesQueryRow
import tachiyomi.data.getUpdatesQuery
import tachiyomi.data.subscribeToList
import tachiyomi.domain.chapter.model.toScanlator
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.updates.model.UpdatesWithRelations
import tachiyomi.domain.updates.repository.UpdatesRepository
import tachiyomi.view.UpdatesView
import kotlin.time.Instant

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class UpdatesRepositoryImpl(
    private val database: Database,
    // SY -->
    private val driver: SqlDriver,
    // SY <--
) : UpdatesRepository {

    override suspend fun awaitWithRead(
        read: Boolean,
        after: Instant,
        limit: Long,
    ): List<UpdatesWithRelations> {
        // Same merged-aware query as the Updates tab (widget included).
        return getUpdatesQuery(
            driver = driver,
            after = after,
            limit = limit,
            read = read,
            started = null,
            bookmarked = null,
            hideExcludedScanlators = 1,
            includedEmpty = true,
            includedCategories = emptyList(),
            excludedEmpty = true,
            excludedCategories = emptyList(),
        ).awaitAsList().distinctBy { it.view.chapterId }.map(::mapUpdatesView)
    }

    override fun subscribeAll(
        after: Instant,
        limit: Long,
        unread: Boolean?,
        started: Boolean?,
        bookmarked: Boolean?,
        hideExcludedScanlators: Boolean,
        includedCategories: List<Long>,
        excludedCategories: List<Long>,
    ): Flow<List<UpdatesWithRelations>> {
        return database.updatesViewQueries
            .getRecentUpdatesWithFilters(
                after = after,
                // Trigger only: the real result comes from UpdatesQuery below.
                limit = 1,
                read = unread?.let { !it },
                started = started?.toLong(),
                bookmarked = bookmarked,
                hideExcludedScanlators = hideExcludedScanlators.toLong(),
                includedEmpty = includedCategories.isEmpty(),
                excludedEmpty = excludedCategories.isEmpty(),
                includedCategories = includedCategories,
                excludedCategories = excludedCategories,
                mapper = ::mapUpdatesWithRelations,
            )
            // SY -->
            .subscribeToList().map {
                getUpdatesQuery(
                    driver = driver,
                    after = after,
                    limit = limit,
                    // invert because unread in Kotlin -> read column in SQL
                    read = unread?.let { !it },
                    started = started?.toLong(),
                    bookmarked = bookmarked,
                    hideExcludedScanlators = hideExcludedScanlators.toLong(),
                    includedEmpty = includedCategories.isEmpty(),
                    excludedEmpty = excludedCategories.isEmpty(),
                    includedCategories = includedCategories,
                    excludedCategories = excludedCategories,
                )
                    .awaitAsList()
                    .map(::mapUpdatesView)
            }
        // SY <--
    }

    override fun subscribeWithRead(
        read: Boolean,
        after: Instant,
        limit: Long,
    ): Flow<List<UpdatesWithRelations>> {
        return getUpdatesByReadStatus(read = read, after = after, limit = limit).subscribeToList()
    }

    private fun getUpdatesByReadStatus(read: Boolean, after: Instant, limit: Long): Query<UpdatesWithRelations> {
        return if (read) {
            database.updatesViewQueries.getReadUpdates(
                after = after,
                until = kotlin.time.Clock.System.now() + kotlin.time.Duration.parse("1d"),
                limit = limit,
                mapper = ::mapUpdatesWithRelations,
            )
        } else {
            database.updatesViewQueries.getUnreadUpdates(
                after = after,
                until = kotlin.time.Clock.System.now() + kotlin.time.Duration.parse("1d"),
                limit = limit,
                mapper = ::mapUpdatesWithRelations,
            )
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun mapUpdatesWithRelations(
        mangaId: Long,
        mangaTitle: String,
        chapterId: Long,
        chapterName: String,
        scanlators: List<String>,
        chapterUrl: String,
        read: Boolean,
        bookmark: Boolean,
        lastPageRead: Int,
        sourceId: Long,
        favorite: Boolean,
        thumbnailUrl: String?,
        coverLastModified: Instant?,
        dateUpload: Instant?,
        dateFetch: Instant,
        excludedScanlator: String?,
        // SY -->
        userTitle: String?,
        userThumbnailUrl: String?,
        // SY <--
    ): UpdatesWithRelations {
        return UpdatesWithRelations(
            mangaId = mangaId,
            // SY -->
            ogMangaTitle = mangaTitle,
            userTitle = userTitle,
            // SY <--
            chapterId = chapterId,
            chapterName = chapterName,
            scanlator = scanlators.toScanlator(),
            chapterUrl = chapterUrl,
            read = read,
            bookmark = bookmark,
            lastPageRead = lastPageRead,
            sourceId = sourceId,
            dateFetch = dateFetch,
            coverData = MangaCover(
                mangaId = mangaId,
                sourceId = sourceId,
                isMangaFavorite = favorite,
                // SY -->
                ogUrl = thumbnailUrl,
                userThumbnailUrl = userThumbnailUrl,
                // SY <--
                lastModified = coverLastModified,
            ),
        )
    }

    // SY -->
    fun mapUpdatesView(row: UpdatesQueryRow): UpdatesWithRelations {
        val updatesView = row.view
        return UpdatesWithRelations(
            mangaId = updatesView.mangaId,
            ogMangaTitle = updatesView.mangaTitle,
            userTitle = updatesView.userTitle,
            chapterId = updatesView.chapterId,
            chapterName = updatesView.chapterName,
            scanlator = updatesView.scanlators.toScanlator(),
            chapterUrl = updatesView.chapterUrl,
            read = updatesView.read,
            bookmark = updatesView.bookmark,
            lastPageRead = updatesView.lastPageRead,
            sourceId = updatesView.sourceId,
            dateFetch = updatesView.dateFetch,
            coverData = MangaCover(
                mangaId = updatesView.mangaId,
                sourceId = updatesView.sourceId,
                isMangaFavorite = updatesView.favorite,
                ogUrl = updatesView.thumbnailUrl,
                userThumbnailUrl = updatesView.userThumbnailUrl,
                lastModified = updatesView.coverLastModified,
            ),
            chapterMangaId = row.chapterMangaId,
            chapterSourceId = row.chapterSourceId,
            chapterOgMangaTitle = row.chapterOgMangaTitle,
        )
    }
    // SY <--
}
