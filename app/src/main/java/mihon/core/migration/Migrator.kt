package mihon.core.migration

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

object Migrator {

    private var result: Deferred<Boolean>? = null

    val isInitialized: Boolean
        get() = result != null

    // P19-503: in-app signal for a failed update migration; a notification
    // alone is invisible when POST_NOTIFICATIONS was declined.
    private val _migrationFailed = MutableStateFlow(false)
    val migrationFailed: StateFlow<Boolean> = _migrationFailed
    val scope = CoroutineScope(Dispatchers.IO + Job())

    fun initialize(
        old: Int,
        new: Int,
        migrations: List<Migration>,
        dryrun: Boolean = false,
        onMigrationComplete: () -> Unit,
        // SY -->
        appliedMigrationVersions: Set<Float>? = null,
        beforeMigrations: (suspend () -> Unit)? = null,
        onMigrationFailure: (() -> Unit)? = null,
        // SY <--
    ) {
        val migrationContext = MigrationContext(dryrun, old)
        val migrationJobFactory = MigrationJobFactory(migrationContext, scope)
        val migrationStrategyFactory = MigrationStrategyFactory(migrationJobFactory, onMigrationComplete)
        val strategy = migrationStrategyFactory.create(old, new, /* SY --> */ appliedMigrationVersions /* SY <-- */)
        // SY -->
        // The pre-update backup must finish before any migration mutates
        // data, and a failed migration must be reported instead of leaving
        // the app silently half-migrated (the version code is not recorded,
        // so it retries on the next launch).
        // No migration range: complete immediately so the migrating
        // screen never flashes on a normal cold start.
        if (old >= new && beforeMigrations == null) {
            // Not a migration: reporting true here made MainActivity set the
            // What's New pending version on every cold start, so the dialog
            // came back after every force stop even once dismissed.
            result = CompletableDeferred(false)
            onMigrationComplete()
            return
        }
        result = scope.async {
            try {
                beforeMigrations?.invoke()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // A failed snapshot never blocks the update (P21-COLD-02).
            }
            val migrated = strategy(migrations).await()
            if (!migrated && old in 1 until new) {
                _migrationFailed.value = true
                onMigrationFailure?.invoke()
            }
            migrated
        }
        // SY <--
    }

    suspend fun await(): Boolean {
        val result = result ?: CompletableDeferred(false)
        return result.await()
    }

    fun release() {
        result = null
    }

    val isRunning: Boolean
        get() = result?.isCompleted == false

    suspend fun awaitAndRelease(): Boolean {
        return await().also { release() }
    }
}
