package mihon.core.migration

/**
 * SY-specific file
 *
 * Which migrations still have to run, tracked separately from versionCode
 * (S1-01). The local versionCode (102, then 103) jumped far past the
 * upstream migration numbering (highest shipped migration: 86), so the old
 * "run versions in (oldVersionCode, newVersionCode]" range would silently
 * skip a future upstream migration numbered 87..103 when it is cherry-picked
 * into a build whose versionCode only moves 103 -> 104.
 *
 * Instead, the set of applied migration versions is persisted
 * (`applied_migration_versions`, app-state, not backed up). A migration runs
 * when it is not in that set and its version is not ahead of the current
 * versionCode, whatever number upstream gave it.
 *
 * Installs from before this tracking have no set: it is seeded with every
 * migration up to [LEGACY_VERSION_CAP] that the old range logic would
 * already have run. The cap matters: an install jumping straight from a
 * pre-tracking build to a build that already contains upstream migration 87
 * must not seed 87 as applied just because 87 < its old versionCode.
 *
 * Rule for new migrations: any version above [LEGACY_VERSION_CAP] works,
 * never reuse a version, and do not renumber upstream migrations to match
 * the local versionCode — the applied set, not the range, decides.
 */
object MigrationSelection {

    /** Highest migration version shipped before applied-version tracking. */
    const val LEGACY_VERSION_CAP = 86f

    /** Applied set inferred for a pre-tracking install at [old] versionCode. */
    fun seedApplied(versions: Collection<Float>, old: Int): Set<Float> {
        val cap = minOf(old.toFloat(), LEGACY_VERSION_CAP)
        return versions.filter { it != Migration.ALWAYS && it <= cap }.toSet()
    }

    fun select(
        migrations: List<Migration>,
        old: Int,
        new: Int,
        applied: Set<Float>?,
    ): List<Migration> {
        if (old == 0) return migrations.filter { it.isAlways }
        if (old > new) return emptyList()
        val effectiveApplied = applied ?: seedApplied(migrations.map { it.version }, old)
        return migrations.filter {
            it.isAlways || (it.version <= new.toFloat() && it.version !in effectiveApplied)
        }
    }

    /** The applied set to persist once [select]'s migrations have succeeded. */
    fun appliedAfter(
        migrations: List<Migration>,
        old: Int,
        new: Int,
        applied: Set<Float>?,
    ): Set<Float> {
        if (old == 0) {
            // Fresh install: current migrations describe upgrades from older
            // data that does not exist here, so they count as applied.
            return migrations.map { it.version }
                .filter { it != Migration.ALWAYS && it <= new.toFloat() }
                .toSet()
        }
        val base = applied ?: seedApplied(migrations.map { it.version }, old)
        if (old > new) return base
        return base + select(migrations, old, new, applied)
            .filter { !it.isAlways }
            .map { it.version }
    }
}
