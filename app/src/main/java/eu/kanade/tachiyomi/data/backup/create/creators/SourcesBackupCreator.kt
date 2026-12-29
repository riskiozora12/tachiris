package eu.kanade.tachiyomi.data.backup.create.creators

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.source.Source
import tachiyomi.domain.source.service.SourceManager

@Inject
class SourcesBackupCreator(
    private val sourceManager: SourceManager,
) {

    suspend operator fun invoke(sourceIds: Set<Long>): List<BackupSource> {
        return sourceIds.map { sourceManager.getOrStub(it).toBackupSource() }
    }

    /** P18-108: every installed/stub source, so a rename syncs even without a manga delta. */
    suspend fun all(extraIds: Set<Long> = emptySet()): List<BackupSource> {
        val byId = LinkedHashMap<Long, BackupSource>()
        (sourceManager.getAll() + sourceManager.getStubSources()).forEach { byId[it.id] = it.toBackupSource() }
        extraIds.forEach { if (it !in byId) byId[it] = sourceManager.getOrStub(it).toBackupSource() }
        return byId.values.toList()
    }
}

private fun Source.toBackupSource() =
    BackupSource(
        name = this.name,
        sourceId = this.id,
        language = this.language,
    )
