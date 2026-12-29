package eu.kanade.tachiyomi.data.backup.restore.restorers

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.repository.ExtensionStoreRepository

@Inject
class ExtensionStoreRestorer(
    private val extensionStoreRepository: ExtensionStoreRepository,
) {

    suspend operator fun invoke(
        backupStore: BackupExtensionStore,
    ) {
        // SY -->
        // The signing key is the trust anchor for extension installs, so a
        // backup/sync payload must not supply or replace it. An existing
        // store keeps its key; a new store starts untrusted until a refresh
        // fetches the key from its index like a freshly added store.
        val existing = extensionStoreRepository.getAll()
            .firstOrNull { it.indexUrl == backupStore.indexUrl }
        // SY <--
        extensionStoreRepository.upsert(
            ExtensionStore(
                indexUrl = backupStore.indexUrl,
                name = backupStore.name,
                badgeLabel = backupStore.badgeLabel ?: backupStore.name,
                // SY -->
                signingKey = existing?.signingKey ?: "",
                // SY <--
                contact = ExtensionStore.Contact(
                    website = backupStore.contactWebsite,
                    discord = backupStore.contactDiscord,
                ),
                isLegacy = backupStore.isLegacy ?: true,
                extensionListUrl = backupStore.extensionListUrl,
                iconUrl = backupStore.iconUrl,
            ),
        )
    }
}
