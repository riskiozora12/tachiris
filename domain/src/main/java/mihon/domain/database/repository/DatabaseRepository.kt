package mihon.domain.database.repository

import kotlinx.coroutines.flow.StateFlow

interface DatabaseRepository {

    /**
     * True while the database is being migrated from an older schema, which happens on its first use after an
     * app update.
     */
    val isMigrating: StateFlow<Boolean>

    /** False until the database has opened once, so migration state is known (P21-COLD-04). */
    val isOpen: StateFlow<Boolean>

    /**
     * Opens the database, migrating it if needed, and throws what made the migration fail.
     */
    suspend fun awaitOpen()
}
