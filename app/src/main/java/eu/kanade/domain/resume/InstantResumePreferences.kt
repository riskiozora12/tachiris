package eu.kanade.domain.resume

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * Item 5: Instant Resume snapshot.
 *
 * A tiny, ID-only record of the last reading position. ReaderViewModel writes it when the
 * reader pauses or closes (next to saveHistory), and MainActivity consumes it on a plain
 * cold start to re-open the reader at that position. It stores *identifiers only* —
 * source, manga, chapter and page index — no titles, URLs, credentials or anything else
 * that could be considered sensitive.
 *
 * The keys live in the app-state namespace ("__APP_STATE_*"), which means:
 *  - they are ALWAYS excluded from .tachibk backups (PreferenceBackupCreator filters
 *    Preference.isAppState keys), so neither the backup format nor its contents change;
 *  - they are wiped together with the app's data and never migrated.
 *
 * A snapshot from an incognito session is never written (ReaderViewModel checks before
 * calling write()), so an existing snapshot from a normal session is never overwritten
 * — or erased — by a private one.
 */
@Inject
@SingleIn(AppScope::class)
class InstantResumePreferences(
    private val preferenceStore: PreferenceStore,
) {
    data class Snapshot(
        val mangaId: Long,
        val chapterId: Long,
        val sourceId: Long,
        /**
         * 0-based page/strip index (what the reader calls requestedPage), or null when
         * unknown — the reader then falls back to the chapter's last read page from the DB.
         */
        val page: Int?,
    )

    // The whole snapshot in one value ("manga|chapter|source|page"), so a
    // write is atomic: four separate keys could be torn by a process kill
    // mid-write and pair one chapter with another chapter's page.
    private val snapshotPref = preferenceStore.getString(
        Preference.appStateKey("instant_resume_snapshot"),
        "",
    )

    // Pre-2.0.0 keys, read only as a fallback so an upgrade keeps its
    // resume position; new writes go to the single snapshot key above.
    private val mangaIdPref = preferenceStore.getLong(Preference.appStateKey("instant_resume_manga"), 0L)
    private val chapterIdPref = preferenceStore.getLong(Preference.appStateKey("instant_resume_chapter"), 0L)
    private val sourceIdPref = preferenceStore.getLong(Preference.appStateKey("instant_resume_source"), 0L)

    // Kept as a Long because the page is nullable: NO_PAGE encodes "unknown" (page 0 is valid).
    private val pagePref = preferenceStore.getLong(Preference.appStateKey("instant_resume_page"), NO_PAGE)

    /**
     * Reads and sanity-checks the snapshot. Returns null when there is nothing usable
     * (reader never opened, app data wiped, or corrupt values) — callers treat that as
     * "old behaviour", exactly as if the feature did not exist.
     */
    fun read(): Snapshot? {
        val stored = snapshotPref.get()
        if (stored.isNotEmpty()) {
            val parts = stored.split("|")
            if (parts.size != 4) return null // corrupt
            val mangaId = parts[0].toLongOrNull() ?: return null
            val chapterId = parts[1].toLongOrNull() ?: return null
            val sourceId = parts[2].toLongOrNull() ?: return null
            val storedPage = parts[3].toLongOrNull() ?: return null
            if (mangaId <= 0L || chapterId <= 0L || sourceId <= 0L) return null
            if (storedPage < NO_PAGE) return null // corrupt: pages are never negative
            return Snapshot(
                mangaId = mangaId,
                chapterId = chapterId,
                sourceId = sourceId,
                page = storedPage.takeIf { it != NO_PAGE }?.toInt(),
            )
        }
        // Legacy fallback (snapshot written before the single-key format).
        val mangaId = mangaIdPref.get()
        val chapterId = chapterIdPref.get()
        val sourceId = sourceIdPref.get()
        if (mangaId <= 0L || chapterId <= 0L || sourceId <= 0L) return null
        val storedPage = pagePref.get()
        if (storedPage < NO_PAGE) return null // corrupt: pages are never negative
        return Snapshot(
            mangaId = mangaId,
            chapterId = chapterId,
            sourceId = sourceId,
            page = storedPage.takeIf { it != NO_PAGE }?.toInt(),
        )
    }

    fun write(mangaId: Long, chapterId: Long, sourceId: Long, page: Int?) {
        snapshotPref.set("$mangaId|$chapterId|$sourceId|${page?.toLong() ?: NO_PAGE}")
    }

    /** Removes an unusable snapshot (nothing to resume to) without touching any other data. */
    fun clear() {
        snapshotPref.set("")
        mangaIdPref.set(0L)
        chapterIdPref.set(0L)
        sourceIdPref.set(0L)
        pagePref.set(NO_PAGE)
    }

    companion object {
        /** Sentinel for "page unknown"; page indices are 0-based, so 0 itself is valid. */
        private const val NO_PAGE: Long = -1L
    }
}
