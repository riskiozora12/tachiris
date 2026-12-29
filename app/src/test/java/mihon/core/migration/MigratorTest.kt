package mihon.core.migration

import io.kotest.assertions.nondeterministic.eventually
import io.mockk.slot
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

class MigratorTest {

    lateinit var migrationCompletedListener: MigrationCompletedListener
    lateinit var migrationContext: MigrationContext
    lateinit var migrationJobFactory: MigrationJobFactory
    lateinit var migrationStrategyFactory: MigrationStrategyFactory

    @BeforeEach
    fun initialize() {
        migrationContext = MigrationContext(false, 0)
        migrationJobFactory = spyk(MigrationJobFactory(migrationContext, CoroutineScope(Dispatchers.Main + Job())))
        migrationCompletedListener = spyk<MigrationCompletedListener>(block = {})
        migrationStrategyFactory = spyk(MigrationStrategyFactory(migrationJobFactory, migrationCompletedListener))
    }

    @Test
    fun initialVersion() = runBlocking {
        val strategy = migrationStrategyFactory.create(0, 1)
        assertInstanceOf(InitialMigrationStrategy::class.java, strategy)

        val migrations = slot<List<Migration>>()
        val execute = strategy(listOf(Migration.of(Migration.ALWAYS) { true }, Migration.of(2f) { false }))

        execute.await()

        verify { migrationJobFactory.create(capture(migrations)) }
        assertEquals(1, migrations.captured.size)
        eventually(2.seconds) { verify { migrationCompletedListener() } }
    }

    @Test
    fun sameVersion() = runBlocking {
        val strategy = migrationStrategyFactory.create(1, 1)
        assertInstanceOf(AppliedMigrationStrategy::class.java, strategy)

        val execute = strategy(listOf(Migration.of(Migration.ALWAYS) { true }, Migration.of(2f) { false }))

        val result = execute.await()
        // Same version succeeds so the applied set gets recorded (S1-01);
        // ALWAYS still runs; 2f is ahead of version 1 and stays deferred.
        assertTrue(result)

        verify(exactly = 1) { migrationJobFactory.create(any()) }
    }

    @Test
    fun sameVersionInitializeIsNotAMigration() = runBlocking {
        var completed = false
        Migrator.initialize(
            old = 105,
            new = 105,
            migrations = emptyList(),
            onMigrationComplete = { completed = true },
        )
        // False, so What's New is not re-armed on every cold start;
        // completion still records the version/applied set.
        assertFalse(Migrator.awaitAndRelease())
        assertTrue(completed)
    }

    @Test
    fun noMigrations() = runBlocking {
        val strategy = migrationStrategyFactory.create(1, 2)
        assertInstanceOf(AppliedMigrationStrategy::class.java, strategy)

        val execute = strategy(emptyList())

        val result = execute.await()
        // Empty chain on upgrade succeeds so the new version is recorded.
        assertTrue(result)

        verify(exactly = 0) { migrationJobFactory.create(any()) }
    }

    @Test
    fun smallMigration() = runBlocking {
        val strategy = migrationStrategyFactory.create(1, 2)
        assertInstanceOf(AppliedMigrationStrategy::class.java, strategy)

        val migrations = slot<List<Migration>>()
        val execute = strategy(listOf(Migration.of(Migration.ALWAYS) { true }, Migration.of(2f) { true }))

        execute.await()

        verify { migrationJobFactory.create(capture(migrations)) }
        assertEquals(2, migrations.captured.size)
        eventually(2.seconds) { verify { migrationCompletedListener() } }
    }

    @Test
    fun largeMigration() = runBlocking {
        val input = listOf(
            Migration.of(Migration.ALWAYS) { true },
            Migration.of(2f) { true },
            Migration.of(3f) { true },
            Migration.of(4f) { true },
            Migration.of(5f) { true },
            Migration.of(6f) { true },
            Migration.of(7f) { true },
            Migration.of(8f) { true },
            Migration.of(9f) { true },
            Migration.of(10f) { true },
        )

        val strategy = migrationStrategyFactory.create(1, 10)
        assertInstanceOf(AppliedMigrationStrategy::class.java, strategy)

        val migrations = slot<List<Migration>>()
        val execute = strategy(input)

        execute.await()

        verify { migrationJobFactory.create(capture(migrations)) }
        assertEquals(10, migrations.captured.size)
        eventually(2.seconds) { verify { migrationCompletedListener() } }
    }

    @Test
    fun withinRangeMigration() = runBlocking {
        val strategy = migrationStrategyFactory.create(1, 2)
        assertInstanceOf(AppliedMigrationStrategy::class.java, strategy)

        val migrations = slot<List<Migration>>()
        val execute = strategy(
            listOf(
                Migration.of(Migration.ALWAYS) { true },
                Migration.of(2f) { true },
                Migration.of(3f) { false },
            ),
        )

        execute.await()

        verify { migrationJobFactory.create(capture(migrations)) }
        assertEquals(2, migrations.captured.size)
        eventually(2.seconds) { verify { migrationCompletedListener() } }
    }

    @Test
    fun upstreamMigrationBelowLocalVersionCodeStillRuns() {
        // S1-01: local versionCode 103 -> 104, upstream migration 87
        // cherry-picked in. The old (103, 104] range skipped it silently.
        val migrations = listOf(
            Migration.of(86f) { true },
            Migration.of(87f) { true },
        )
        val selected = MigrationSelection.select(migrations, old = 103, new = 104, applied = setOf(86f))
        assertEquals(listOf(87f), selected.map { it.version })
        // Pre-tracking install jumping straight to the build containing 87:
        // the seed cap must not mark 87 applied just because 87 < 103.
        val seeded = MigrationSelection.select(migrations, old = 103, new = 104, applied = null)
        assertEquals(listOf(87f), seeded.map { it.version })
        assertEquals(
            setOf(86f, 87f),
            MigrationSelection.appliedAfter(migrations, old = 103, new = 104, applied = null),
        )
    }

    @Test
    fun appliedAndFutureMigrationsDoNotRun() {
        val migrations = listOf(
            Migration.of(Migration.ALWAYS) { true },
            Migration.of(87f) { true },
            Migration.of(200f) { true },
        )
        val selected = MigrationSelection.select(migrations, old = 103, new = 104, applied = setOf(87f))
        assertEquals(listOf(Migration.ALWAYS), selected.map { it.version })
        // Downgrade runs nothing.
        assertEquals(
            emptyList<Float>(),
            MigrationSelection.select(migrations, old = 104, new = 103, applied = emptySet())
                .map { it.version },
        )
        // Fresh install marks current migrations applied without running them.
        assertEquals(
            setOf(87f),
            MigrationSelection.appliedAfter(migrations, old = 0, new = 104, applied = null),
        )
    }

    companion object {

        @OptIn(DelicateCoroutinesApi::class)
        val mainThreadSurrogate = newSingleThreadContext("UI thread")

        @BeforeAll
        @JvmStatic
        fun setUp() {
            Dispatchers.setMain(mainThreadSurrogate)
        }

        @AfterAll
        @JvmStatic
        fun tearDown() {
            Dispatchers.resetMain() // reset the main dispatcher to the original Main dispatcher
            mainThreadSurrogate.close()
        }
    }
}
