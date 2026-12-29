package mihon.core.migration

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch

interface MigrationStrategy {
    operator fun invoke(migrations: List<Migration>): Deferred<Boolean>
}

class DefaultMigrationStrategy(
    private val migrationJobFactory: MigrationJobFactory,
    private val migrationCompletedListener: MigrationCompletedListener,
    private val scope: CoroutineScope,
    // SY -->
    private val emptyIsSuccess: Boolean = false,
    // SY <--
) : MigrationStrategy {

    override operator fun invoke(migrations: List<Migration>): Deferred<Boolean> = with(scope) {
        if (migrations.isEmpty()) {
            // On an upgrade with no migrations in range, nothing to migrate
            // is success: the completion listener records the new version
            // instead of retrying an empty chain every launch.
            if (emptyIsSuccess) {
                launch { migrationCompletedListener() }.start()
            }
            return@with CompletableDeferred(emptyIsSuccess)
        }

        val chain = migrationJobFactory.create(migrations)

        launch {
            if (chain.await()) migrationCompletedListener()
        }.start()

        chain
    }
}

class InitialMigrationStrategy(private val strategy: DefaultMigrationStrategy) : MigrationStrategy {

    override operator fun invoke(migrations: List<Migration>): Deferred<Boolean> {
        return strategy(migrations.filter { it.isAlways })
    }
}

class NoopMigrationStrategy(val state: Boolean) : MigrationStrategy {

    override fun invoke(migrations: List<Migration>): Deferred<Boolean> {
        return CompletableDeferred(state)
    }
}

class VersionRangeMigrationStrategy(
    private val versions: IntRange,
    private val strategy: DefaultMigrationStrategy,
) : MigrationStrategy {

    override operator fun invoke(migrations: List<Migration>): Deferred<Boolean> {
        return strategy(migrations.filter { it.isAlways || it.version.toInt() in versions })
    }
}

// SY -->

/**
 * Runs the migrations [MigrationSelection] says are still unapplied, instead
 * of a versionCode range that would skip upstream migrations numbered below
 * the local versionCode (S1-01).
 */
class AppliedMigrationStrategy(
    private val old: Int,
    private val new: Int,
    private val applied: Set<Float>?,
    private val strategy: DefaultMigrationStrategy,
) : MigrationStrategy {

    override operator fun invoke(migrations: List<Migration>): Deferred<Boolean> {
        return strategy(MigrationSelection.select(migrations, old, new, applied))
    }
}
// SY <--
