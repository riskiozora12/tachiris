package eu.kanade.tachiyomi.data.download

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class StoragePauseGateTest {

    // UND-02: a full disk / revoked SAF folder must pause the queue once,
    // not drain it into one ERROR per queued chapter.
    @Test
    fun `only the first storage failure of a run may pause and notify`() {
        val gate = StoragePauseGate()

        gate.tryAcquire() shouldBe true
        gate.tryAcquire() shouldBe false
        gate.tryAcquire() shouldBe false
    }

    @Test
    fun `a new run may pause again after reset`() {
        val gate = StoragePauseGate()
        gate.tryAcquire() shouldBe true

        gate.reset()

        gate.tryAcquire() shouldBe true
        gate.tryAcquire() shouldBe false
    }
}
