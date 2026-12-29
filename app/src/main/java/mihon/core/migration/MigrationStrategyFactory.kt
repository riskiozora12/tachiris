package mihon.core.migration

class MigrationStrategyFactory(
    private val factory: MigrationJobFactory,
    private val migrationCompletedListener: MigrationCompletedListener,
) {

    fun create(
        old: Int,
        new: Int,
        // SY --> applied migration versions, tracked apart from versionCode (S1-01)
        applied: Set<Float>? = null,
        // SY <--
    ): MigrationStrategy {
        val strategy = when {
            old == 0 -> InitialMigrationStrategy(
                strategy = DefaultMigrationStrategy(
                    factory,
                    migrationCompletedListener,
                    Migrator.scope,
                    // SY --> record version + applied set even with no ALWAYS migration
                    emptyIsSuccess = true,
                    // SY <--
                ),
            )
            // SY --> downgrade runs nothing; same version still runs any
            // migration the applied set says was never applied (S1-01)
            old > new -> NoopMigrationStrategy(false)
            else -> AppliedMigrationStrategy(
                old = old,
                new = new,
                applied = applied,
                strategy = DefaultMigrationStrategy(
                    factory,
                    migrationCompletedListener,
                    Migrator.scope,
                    emptyIsSuccess = true,
                ),
            )
            // SY <--
        }
        return strategy
    }
}
