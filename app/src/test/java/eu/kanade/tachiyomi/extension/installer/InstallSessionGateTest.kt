package eu.kanade.tachiyomi.extension.installer

import eu.kanade.tachiyomi.extension.installer.InstallSessionGate.CancelResult
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class InstallSessionGateTest {

    @Test
    fun `cancel before the session exists blocks the commit`() {
        val gate = InstallSessionGate()
        val token = gate.register()

        gate.requestCancel(token) shouldBe CancelResult.CANCELLED_BEFORE_COMMIT
        gate.isCancelled(token) shouldBe true
        gate.tryCommit(token) shouldBe false
        gate.finish(token) shouldBe true
    }

    @Test
    fun `cancel after commit loses and the real result is reported`() {
        val gate = InstallSessionGate()
        val token = gate.register()

        gate.tryCommit(token) shouldBe true
        gate.requestCancel(token) shouldBe CancelResult.ALREADY_COMMITTED
        gate.isCancelled(token) shouldBe false
        gate.finish(token) shouldBe true
    }

    @Test
    fun `only the first terminal result finishes the install`() {
        val gate = InstallSessionGate()
        val token = gate.register()

        gate.finish(token) shouldBe true
        gate.finish(token) shouldBe false
        gate.requestCancel(token) shouldBe CancelResult.NOT_ACTIVE
        gate.tryCommit(token) shouldBe false
    }

    @Test
    fun `cancelling one install does not touch another`() {
        val gate = InstallSessionGate()
        val first = gate.register()
        val second = gate.register()

        gate.requestCancel(first) shouldBe CancelResult.CANCELLED_BEFORE_COMMIT
        gate.tryCommit(second) shouldBe true
        gate.finish(second) shouldBe true
        gate.finish(first) shouldBe true
    }

    @Test
    fun `a token from another gate is not active`() {
        val gate = InstallSessionGate()
        val foreign = InstallSessionGate().register()

        gate.requestCancel(foreign) shouldBe CancelResult.NOT_ACTIVE
        gate.tryCommit(foreign) shouldBe false
        gate.finish(foreign) shouldBe false
    }
}
