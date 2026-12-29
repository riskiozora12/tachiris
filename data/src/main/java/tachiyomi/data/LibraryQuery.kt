package tachiyomi.data

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import exh.source.MERGED_SOURCE_ID
import tachiyomi.view.LibraryView

/**
 * SY-specific file
 */
private val mapper = { cursor: SqlCursor ->
    LibraryView(
        id = cursor.getLong(0)!!,
        source_id = cursor.getLong(1)!!,
        remote_url = cursor.getString(2)!!,
        remote_title = cursor.getString(3)!!,
        remote_author = cursor.getString(4),
        remote_artist = cursor.getString(5),
        remote_description = cursor.getString(6),
        remote_genre = cursor.getString(7)?.let(StringListColumnAdapter::decode),
        remote_status = MangaStatusColumnAdapter.decode(cursor.getLong(8)!!),
        remote_cover = cursor.getString(9),
        remote_update_strategy = UpdateStrategyColumnAdapter.decode(cursor.getLong(10)!!),
        remote_memo = MemoColumnAdapter.decode(cursor.getBytes(11)!!),
        remote_alt_titles = StringListColumnAdapter.decode(cursor.getString(12)!!),
        remote_banner = cursor.getString(13),
        remote_language = cursor.getString(14),
        remote_original_language = cursor.getString(15),
        remote_content_rating = cursor.getLong(16)?.let(ContentRatingColumnAdapter::decode),
        remote_rating = cursor.getString(17)?.let(MangaRatingColumnAdapter::decode),
        remote_reading_mode = cursor.getLong(18),
        remote_external_links = ExternalLinksColumnAdapter.decode(cursor.getString(19)!!),
        remote_extra_info = ExtraInfoColumnAdapter.decode(cursor.getString(20)!!),
        remote_trackers = MangaTrackersColumnAdapter.decode(cursor.getString(21)!!),
        remote_stats = MangaStatsColumnAdapter.decode(cursor.getString(22)!!),
        // Entries read outside the library have no favorite time, which the view's type cannot hold
        user_favorite_at = InstantColumnAdapter.decode(cursor.getLong(23) ?: 0L),
        user_notes = cursor.getString(24)!!,
        user_reader_flags = cursor.getLong(25)!!,
        user_chapter_flags = cursor.getLong(26)!!,
        state_chapter_last_update = cursor.getLong(27)?.let(InstantColumnAdapter::decode),
        state_chapter_next_update = cursor.getLong(28)?.let(InstantColumnAdapter::decode),
        state_chapter_fetch_interval = cursor.getLong(29)!!,
        state_cover_last_modified = cursor.getLong(30)?.let(InstantColumnAdapter::decode),
        state_initialized = cursor.getLong(31)!! == 1L,
        state_last_modified_at = cursor.getLong(32)!!,
        state_version = cursor.getLong(33)!!,
        state_is_syncing = cursor.getLong(34)!!,
        user_title = cursor.getString(35),
        user_author = cursor.getString(36),
        user_artist = cursor.getString(37),
        user_thumbnail_url = cursor.getString(38),
        user_description = cursor.getString(39),
        user_genre = cursor.getString(40)?.let(StringListColumnAdapter::decode),
        user_status = cursor.getLong(41),
        totalCount = cursor.getLong(42)!!,
        readCount = cursor.getDouble(43)!!,
        latestUpload = cursor.getLong(44)?.let(InstantColumnAdapter::decode),
        chapterFetchedAt = cursor.getLong(45)?.let(InstantColumnAdapter::decode),
        lastRead = cursor.getLong(46)?.let(InstantColumnAdapter::decode),
        bookmarkCount = cursor.getDouble(47)!!,
        categories = cursor.getString(48)!!,
    )
}

fun getLibraryQuery(
    driver: SqlDriver,
    condition: String = "M.user_favorite_at IS NOT NULL",
    restrictToLibrary: Boolean = true,
): LibraryQuery {
    return LibraryQuery(
        driver,
        condition,
        restrictToLibrary,
    )
}

/**
 * Tables whose mutations can change the result of this query. Used for the reactive
 * subscription: the generated queries notify changes per table, so a raw query that
 * wants Flow support must declare the same set itself.
 */
private val LIBRARY_QUERY_KEYS = arrayOf(
    "manga",
    "chapter",
    "manga_category",
    "history",
    "excluded_scanlator",
    "merged_entry",
    "merge",
)

class LibraryQuery(
    val driver: SqlDriver,
    val condition: String = "M.user_favorite_at IS NOT NULL",
    // The chapter/category subqueries below only scan library rows for speed.
    // A condition that selects non-library rows must lift that restriction, or
    // the counts it filters on can never exist (DB6-01).
    val restrictToLibrary: Boolean = true,
) : Query<LibraryView>(mapper) {

    private val libraryFilter: String
        get() = if (restrictToLibrary) "user_favorite_at IS NOT NULL" else "1 = 1"

    override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> {
        return driver.executeQuery(
            null,
            """
            WITH merged_base AS MATERIALIZED (
                SELECT
                    chapter.id,
                    chapter.manga_id,
                    (CASE WHEN chapter.remote_number IS NULL OR chapter.remote_number IN ('', 'nan') THEN -1 WHEN chapter.remote_number GLOB '*[a-i]' AND chapter.remote_number NOT LIKE '%.%' THEN CAST(chapter.remote_number AS REAL) + (unicode(substr(chapter.remote_number, -1)) - 96) / 10.0 ELSE CAST(chapter.remote_number AS REAL) END) AS remote_chapter_number,
                    chapter.remote_date_upload,
                    chapter.state_date_fetch,
                    chapter.user_read,
                    chapter.user_bookmark,
                    ME.merge_id,
                    ME.chapter_priority,
                    MG.chapter_sort_mode AS sort_mode
                FROM chapter
                JOIN merged_entry AS ME
                ON ME.manga_id = chapter.manga_id
                JOIN merge AS MG
                ON MG.manga_id = ME.merge_id
                -- Only the chapters of favorited merges can ever be needed by the second half
                WHERE ME.merge_id IN (SELECT id FROM manga WHERE $libraryFilter)
                -- SQLite CASE evaluates lazily: with an empty excluded_scanlator table the
                -- json_each branch is never touched at all
                AND CASE WHEN EXISTS (SELECT 1 FROM excluded_scanlator ES0 WHERE ES0.manga_id = chapter.manga_id)
                    THEN EXISTS (
                        SELECT 1
                        FROM json_each(iif(json_array_length(chapter.remote_scanlators) = 0, '[""]', chapter.remote_scanlators)) S
                        WHERE S.value NOT IN (SELECT scanlator FROM excluded_scanlator ES WHERE ES.manga_id = ME.merge_id)
                    )
                    ELSE 1 END
            )
            SELECT
                M.*,
                coalesce(C.total, 0) AS totalCount,
                coalesce(C.readCount, 0) AS readCount,
                C.latestUpload AS latestUpload,
                C.fetchedAt AS chapterFetchedAt,
                -- Joining history to every chapter is the slowest part of the query, and only entries with excluded
                -- scanlators need the chapters to leave theirs out
                -- Table-level gate: without any excluded scanlator the plain max() branch is
                -- taken and the json_each branch is never evaluated
                CASE WHEN EXISTS (SELECT 1 FROM excluded_scanlator ES0 WHERE ES0.manga_id = M.id)
                THEN (
                    SELECT max(history.read_at)
                    FROM history
                    JOIN chapter
                    ON chapter.id = history.chapter_id
                    WHERE history.manga_id = M.id
                    AND                     EXISTS (
                        SELECT 1
                        FROM json_each((CASE WHEN json_valid(chapter.remote_scanlators) AND json_type(chapter.remote_scanlators) = 'array' AND json_array_length(chapter.remote_scanlators) > 0 THEN chapter.remote_scanlators ELSE '[""]' END)) S
                        WHERE S.value NOT IN (SELECT scanlator FROM excluded_scanlator ES WHERE ES.manga_id = chapter.manga_id)
                    )
                )
                ELSE (SELECT max(history.read_at) FROM history WHERE history.manga_id = M.id)
                END AS lastRead,
                coalesce(C.bookmarkCount, 0) AS bookmarkCount,
                coalesce(MC.categories, '0') AS categories
            FROM manga M
            LEFT JOIN (
                SELECT
                    chapter.manga_id,
                    count(*) AS total,
                    sum(user_read) AS readCount,
                    max(chapter.remote_date_upload) AS latestUpload,
                    max(chapter.state_date_fetch) AS fetchedAt,
                    sum(chapter.user_bookmark) AS bookmarkCount
                FROM chapter
                -- Only favorite entries are shown in the library, skip their chapters
                WHERE chapter.manga_id IN (SELECT id FROM manga WHERE $libraryFilter)
                -- SQLite CASE evaluates lazily: with an empty excluded_scanlator table the
                -- json_each branch is never touched at all
                AND CASE WHEN EXISTS (SELECT 1 FROM excluded_scanlator ES0 WHERE ES0.manga_id = chapter.manga_id)
                    THEN EXISTS (
                        SELECT 1
                        FROM json_each((CASE WHEN json_valid(chapter.remote_scanlators) AND json_type(chapter.remote_scanlators) = 'array' AND json_array_length(chapter.remote_scanlators) > 0 THEN chapter.remote_scanlators ELSE '[""]' END)) S
                        WHERE S.value NOT IN (SELECT scanlator FROM excluded_scanlator ES WHERE ES.manga_id = chapter.manga_id)
                    )
                    ELSE 1 END
                GROUP BY chapter.manga_id
            ) AS C
            ON M.id = C.manga_id
            LEFT JOIN (
                SELECT manga_id, group_concat(category_id) AS categories
                FROM manga_category
                WHERE manga_id IN (SELECT id FROM manga WHERE $libraryFilter)
                GROUP BY manga_id
            ) AS MC
            ON MC.manga_id = M.id
            WHERE $condition AND M.source_id <> $MERGED_SOURCE_ID
            UNION ALL
            SELECT
                M.*,
                coalesce(C.total, 0) AS totalCount,
                coalesce(C.readCount, 0) AS readCount,
                C.latestUpload AS latestUpload,
                C.fetchedAt AS chapterFetchedAt,
                -- The history of the merged entries, read by entry rather than joined to every chapter
                (
                    SELECT max(history.read_at)
                    FROM history
                    JOIN chapter
                    ON chapter.id = history.chapter_id
                    WHERE history.manga_id IN (SELECT merged_entry.manga_id FROM merged_entry WHERE merged_entry.merge_id = M.id)
                    AND CASE WHEN EXISTS (SELECT 1 FROM excluded_scanlator ES0 WHERE ES0.manga_id = chapter.manga_id)
                        THEN EXISTS (
                            SELECT 1
                            FROM json_each(iif(json_array_length(chapter.remote_scanlators) = 0, '[""]', chapter.remote_scanlators)) S
                            WHERE S.value NOT IN (SELECT scanlator FROM excluded_scanlator ES WHERE ES.manga_id = M.id)
                        )
                        ELSE 1 END
                ) AS lastRead,
                coalesce(C.bookmarkCount, 0) AS bookmarkCount,
                coalesce(MC.categories, '0') AS categories
            FROM manga M
            LEFT JOIN (
                SELECT
                    base.merge_id,
                    count(*) AS total,
                    sum(base.user_read) AS readCount,
                    max(base.remote_date_upload) AS latestUpload,
                    max(base.state_date_fetch) AS fetchedAt,
                    sum(base.user_bookmark) AS bookmarkCount
                FROM merged_base AS base
                WHERE base.sort_mode IN (0, 1)
                OR (base.sort_mode = 2 AND (
                    base.remote_chapter_number < 0
                    OR NOT EXISTS (
                        SELECT 1 FROM merged_base AS base2
                        WHERE base2.merge_id = base.merge_id
                        AND base2.remote_chapter_number = base.remote_chapter_number
                        AND base2.manga_id != base.manga_id
                        AND (
                            base2.chapter_priority < base.chapter_priority
                            OR (base2.chapter_priority = base.chapter_priority AND base2.manga_id < base.manga_id)
                        )
                    )
                ))
                OR (base.sort_mode = 3 AND base.manga_id = (
                    SELECT base2.manga_id FROM merged_base AS base2
                    WHERE base2.merge_id = base.merge_id
                    GROUP BY base2.manga_id
                    ORDER BY count(*) DESC, base2.manga_id
                    LIMIT 1
                ))
                OR (base.sort_mode = 4 AND base.manga_id = (
                    SELECT base2.manga_id FROM merged_base AS base2
                    WHERE base2.merge_id = base.merge_id
                    AND base2.remote_chapter_number >= 0
                    GROUP BY base2.manga_id
                    ORDER BY max(base2.remote_chapter_number) DESC, base2.manga_id
                    LIMIT 1
                ))
                GROUP BY base.merge_id
            ) AS C
            ON C.merge_id = M.id
            LEFT JOIN (
                SELECT manga_id, group_concat(category_id) AS categories
                FROM manga_category
                WHERE manga_id IN (SELECT id FROM manga WHERE $libraryFilter)
                GROUP BY manga_id
            ) AS MC
            ON MC.manga_id = M.id
            WHERE $condition AND M.source_id = $MERGED_SOURCE_ID;
            """.trimIndent(),
            mapper,
            parameters = 0,
        )
    }

    override fun addListener(listener: Listener) {
        driver.addListener(*LIBRARY_QUERY_KEYS, listener = listener)
    }

    override fun removeListener(listener: Listener) {
        driver.removeListener(*LIBRARY_QUERY_KEYS, listener = listener)
    }

    override fun toString(): String = "LibraryQuery.sq:get"
}
