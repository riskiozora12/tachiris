package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem
import kotlinx.coroutines.flow.first
import logcat.LogPriority
import logcat.logcat
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.MangaTombstoneKey
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.repository.SourceCategoryRepository
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * SY-specific file
 */
private const val LOG_TAG = "SyncDeletions"

internal const val TOMBSTONE_MANGA = "manga"
internal const val TOMBSTONE_CHAPTER = "chapter"
internal const val TOMBSTONE_HISTORY = "history"
internal const val TOMBSTONE_CATEGORY = "category"

internal data class MangaTombstone(val manga: MangaTombstoneKey, val actionTimeSeconds: Long?)

internal data class ChapterTombstone(val chapter: ChapterTombstoneKey, val actionTimeSeconds: Long?)

// SY --> P11-104: category tombstones carry their action time like manga/chapter/history do,
// so a local edit made after the deletion is not erased by it.
internal data class CategoryTombstone(val key: CategoryTombstoneKey, val actionTimeSeconds: Long?)

internal data class SourceCategoryTombstone(val uid: Long, val actionTimeSeconds: Long?)
// SY <--

internal class DeletionPlan(
    val manga: List<MangaTombstone>,
    val chapters: List<ChapterTombstone>,
    val history: List<ChapterTombstone>,
    val categories: List<CategoryTombstone>,
    val sourceCategories: List<SourceCategoryTombstone>,
    val skippedKinds: Set<String>,
    val unreadable: Int,
) {
    val undatedManga: Int get() = manga.count { it.actionTimeSeconds == null }
}

internal class LocalLibrary(
    val manga: MangaRepository,
    val chapters: ChapterRepository,
    val history: HistoryRepository,
    val categories: CategoryRepository,
    val sourceCategories: SourceCategoryRepository,
)

private val BackupDeletedItem.datedActionTimeSeconds: Long? get() = actionTimeSeconds.takeIf { it > 0 }

internal fun deletionPlan(deletions: List<BackupDeletedItem>): DeletionPlan {
    val manga = mutableListOf<MangaTombstone>()
    val chapters = mutableListOf<ChapterTombstone>()
    val history = mutableListOf<ChapterTombstone>()
    val categories = mutableListOf<CategoryTombstone>()
    val sourceCategories = mutableListOf<SourceCategoryTombstone>()
    val skipped = mutableSetOf<String>()
    var unreadable = 0

    deletions.forEach { item ->
        val read = when (item.kind) {
            TOMBSTONE_MANGA -> parseMangaTombstoneKey(item.key)?.let { manga += MangaTombstone(it, item.datedActionTimeSeconds) }
            TOMBSTONE_CHAPTER ->
                parseChapterTombstoneKey(item.key)?.let { chapters += ChapterTombstone(it, item.datedActionTimeSeconds) }
            TOMBSTONE_HISTORY ->
                parseChapterTombstoneKey(item.key)?.let { history += ChapterTombstone(it, item.datedActionTimeSeconds) }
            TOMBSTONE_CATEGORY ->
                parseCategoryTombstoneKey(item.key)?.let { categories += CategoryTombstone(it, item.datedActionTimeSeconds) }
            ITEM_KIND_SOURCE_CATEGORY ->
                parseSourceCategoryItemKey(item.key)?.let {
                    sourceCategories += SourceCategoryTombstone(it, item.datedActionTimeSeconds)
                }
            else -> {
                skipped += item.kind
                return@forEach
            }
        }
        if (read == null) unreadable++
    }

    return DeletionPlan(manga, chapters, history, categories, sourceCategories, skipped, unreadable)
}

private class TombstoneSection(
    val kind: String,
    val enabled: Boolean,
    val hasTombstones: Boolean,
    val delete: suspend () -> Int,
)

internal suspend fun applyDeletions(
    plan: DeletionPlan,
    library: LocalLibrary,
    options: SyncSettings,
    nowSeconds: Long = Clock.System.now().epochSeconds,
) {
    val sections = listOf(
        TombstoneSection(TOMBSTONE_MANGA, options.libraryEntries, plan.manga.isNotEmpty()) {
            library.deleteManga(plan.manga, nowSeconds)
        },
        TombstoneSection(TOMBSTONE_CHAPTER, options.chapters, plan.chapters.isNotEmpty()) {
            library.deleteChapters(plan.chapters, nowSeconds)
        },
        TombstoneSection(TOMBSTONE_HISTORY, options.history, plan.history.isNotEmpty()) {
            library.deleteHistory(plan.history, nowSeconds)
        },
        TombstoneSection(TOMBSTONE_CATEGORY, options.categories, plan.categories.isNotEmpty()) {
            library.deleteCategories(plan.categories)
        },
        TombstoneSection(ITEM_KIND_SOURCE_CATEGORY, options.sourceCategories, plan.sourceCategories.isNotEmpty()) {
            library.deleteSourceCategories(plan.sourceCategories)
        },
    )
    val skipped = plan.skippedKinds.toMutableSet()
    val deleted = linkedMapOf<String, Int>()
    sections.forEach { section ->
        if (section.enabled) {
            deleted[section.kind] = section.delete()
        } else if (section.hasTombstones) {
            skipped += section.kind
        }
    }

    logcat(LOG_TAG, LogPriority.DEBUG) {
        "Applied tombstones $deleted, undated manga ${plan.undatedManga} skipped, " +
            "unreadable ${plan.unreadable}, not applied kinds $skipped"
    }
}

private suspend fun LocalLibrary.deleteManga(tombstones: List<MangaTombstone>, nowSeconds: Long): Int =
    tombstones.count { tombstone ->
        val actionTimeSeconds = tombstone.actionTimeSeconds
            ?.let { clampTombstoneActionTime(it, nowSeconds) } ?: return@count false
        val local = manga.getMangaByUrlAndSourceId(tombstone.manga.url, tombstone.manga.sourceId)
        if (local == null || local.lastModifiedAt.isNotOlderThan(actionTimeSeconds)) return@count false
        manga.deleteManga(local.id)
        true
    }

private suspend fun LocalLibrary.deleteChapters(tombstones: List<ChapterTombstone>, nowSeconds: Long): Int {
    val chapterIds = tombstones.mapNotNull { tombstone ->
        val actionTimeSeconds = tombstone.actionTimeSeconds?.let { clampTombstoneActionTime(it, nowSeconds) }
        localChapter(tombstone.chapter)?.takeUnless { it.lastModifiedAt.isNotOlderThan(actionTimeSeconds) }?.id
    }
    if (chapterIds.isNotEmpty()) chapters.removeChaptersWithIds(chapterIds)
    return chapterIds.size
}

private suspend fun LocalLibrary.deleteHistory(tombstones: List<ChapterTombstone>, nowSeconds: Long): Int {
    val chapterIdsByActionTime = tombstones
        .mapNotNull { tombstone ->
            val actionTimeSeconds = tombstone.actionTimeSeconds?.let { clampTombstoneActionTime(it, nowSeconds) }
            localChapter(tombstone.chapter)?.let { it.id to actionTimeSeconds }
        }
        .groupBy({ (_, actionTimeSeconds) -> actionTimeSeconds }, { (chapterId, _) -> chapterId })
    chapterIdsByActionTime.forEach { (actionTimeSeconds, chapterIds) ->
        history.deleteHistory(chapterIds, actionTimeSeconds)
    }
    return chapterIdsByActionTime.values.sumOf { it.size }
}

private suspend fun LocalLibrary.deleteCategories(tombstones: List<CategoryTombstone>): Int {
    if (tombstones.isEmpty()) return 0
    val localCategories = categories.getAll().filterNot(Category::isSystemCategory)
    val categoryIds = tombstones
        .mapNotNull { tombstone ->
            localCategories.firstOrNull { it.matches(tombstone.key) }
                // SY --> P11-104: a dated tombstone older than (or as old as) the local edit loses;
                // an undated legacy tombstone keeps deleting, as before.
                ?.takeUnless { it.lastModifiedAt.isNotOlderThan(tombstone.actionTimeSeconds) }
                // SY <--
        }
        .map { it.id }
        .distinct()
    if (categoryIds.isNotEmpty()) categories.deleteAll(categoryIds)
    return categoryIds.size
}

private suspend fun LocalLibrary.deleteSourceCategories(tombstones: List<SourceCategoryTombstone>): Int {
    if (tombstones.isEmpty()) return 0
    val local = sourceCategories.getCategoriesAsFlow().first()
    val categoryIds = tombstones
        .mapNotNull { tombstone ->
            local.firstOrNull { it.uid == tombstone.uid }
                // SY --> P11-104: same time gate as categories.
                ?.takeUnless { it.lastModifiedAt.isNotOlderThan(tombstone.actionTimeSeconds) }
                // SY <--
        }
        .map { it.id }
        .distinct()
    if (categoryIds.isNotEmpty()) sourceCategories.deleteAll(categoryIds)
    return categoryIds.size
}

private fun Category.matches(tombstone: CategoryTombstoneKey): Boolean = when {
    tombstone.uid != null -> uid == tombstone.uid
    tombstone.name != null -> name == tombstone.name
    else -> false
}

private suspend fun LocalLibrary.localChapter(key: ChapterTombstoneKey) =
    manga.getMangaByUrlAndSourceId(key.manga.url, key.manga.sourceId)
        ?.let { chapters.getChapterByUrlAndMangaId(key.chapterUrl, it.id) }

private fun Long.isNotOlderThan(actionTimeSeconds: Long?): Boolean = actionTimeSeconds != null && this >= actionTimeSeconds

internal fun Long.epochMillisToSeconds(): Long = Instant.fromEpochMilliseconds(this).epochSeconds
