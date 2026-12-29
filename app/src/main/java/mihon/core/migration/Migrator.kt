package mihon.core.migration

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async

object Migrator {

    private var result: Deferred<Boolean>? = null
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
            result = CompletableDeferred(true)
            onMigrationComplete()
            return
        }
        result = scope.async {
            beforeMigrations?.invoke()
            val migrated = strategy(migrations).await()
            if (!migrated && old in 1..new) {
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
