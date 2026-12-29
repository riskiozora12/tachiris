package eu.kanade.tachiyomi.data.maintenance

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 *
 * B8-01: maintenance retries are bounded. A permanent failure (disk full,
 * corrupt DB) must stop re-running retention+VACUUM forever, and waiting
 * for idle/charging must eventually give up for that period.
 */
class DatabaseMaintenanceWorkerTest {

    @Test
    fun `error retries stop at the cap`() {
        DatabaseMaintenanceWorker.shouldRetryAfterError(0) shouldBe true
        DatabaseMaintenanceWorker.shouldRetryAfterError(
            DatabaseMaintenanceWorker.MAX_ERROR_ATTEMPTS - 1,
        ) shouldBe true
        DatabaseMaintenanceWorker.shouldRetryAfterError(
            DatabaseMaintenanceWorker.MAX_ERROR_ATTEMPTS,
        ) shouldBe false
        DatabaseMaintenanceWorker.shouldRetryAfterError(100) shouldBe false
    }

    @Test
    fun `gate retries stop at their larger cap`() {
        DatabaseMaintenanceWorker.shouldRetryAfterGate(0) shouldBe true
        DatabaseMaintenanceWorker.shouldRetryAfterGate(
            DatabaseMaintenanceWorker.MAX_GATE_ATTEMPTS - 1,
        ) shouldBe true
        DatabaseMaintenanceWorker.shouldRetryAfterGate(
            DatabaseMaintenanceWorker.MAX_GATE_ATTEMPTS,
        ) shouldBe false
        // Waiting for idle is legitimate longer than retrying a failure.
        (DatabaseMaintenanceWorker.MAX_GATE_ATTEMPTS > DatabaseMaintenanceWorker.MAX_ERROR_ATTEMPTS) shouldBe true
    }
}
