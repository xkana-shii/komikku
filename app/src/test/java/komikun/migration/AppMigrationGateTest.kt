// KUN -->
package komikun.migration

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test

class AppMigrationGateTest {

    @Test
    fun `a completed launch migration clears the migrating flag and records the result`() = runBlocking<Unit> {
        val gate = AppMigrationGate(
            initialMigrating = true,
            awaitMigration = { true },
        )

        gate.await(isLaunch = true) shouldBe true
        gate.isMigrating.value shouldBe false
        gate.didMigration shouldBe true
    }

    @Test
    fun `a recreated activity clears migrating but does not report a launch migration`() = runBlocking<Unit> {
        val gate = AppMigrationGate(
            initialMigrating = true,
            awaitMigration = { true },
        )

        gate.await(isLaunch = false) shouldBe true
        gate.isMigrating.value shouldBe false
        gate.didMigration shouldBe false
    }

    @Test
    fun `a failed migration await clears the migrating flag and is reported as not completed`() = runBlocking<Unit> {
        val gate = AppMigrationGate(
            initialMigrating = true,
            awaitMigration = { error("migration failed") },
        )

        gate.await(isLaunch = true) shouldBe false
        gate.isMigrating.value shouldBe false
        gate.didMigration shouldBe false
    }

    @Test
    fun `cancellation still clears the migrating flag and propagates`() = runBlocking<Unit> {
        val gate = AppMigrationGate(
            initialMigrating = true,
            awaitMigration = { throw CancellationException("activity recreated") },
        )

        val failure = runCatching { gate.await(isLaunch = true) }.exceptionOrNull()
        (failure is CancellationException) shouldBe true
        gate.isMigrating.value shouldBe false
        gate.didMigration shouldBe false
    }

    @Test
    fun `a recreated activity awaits the same in-flight migration instead of dropping the screen`() = runBlocking<Unit> {
        val result = CompletableDeferred<Boolean>()
        val awaitMigration: suspend () -> Boolean = { result.await() }

        val first = AppMigrationGate(initialMigrating = true, awaitMigration = awaitMigration)
        val firstJob = launch { first.await(isLaunch = true) }
        yield()
        firstJob.cancelAndJoin()
        // Rotation cancelled the old Activity's await only; its own flag is cleared, while the
        // recreated Activity sees the migration still running and keeps the migrating screen.
        first.isMigrating.value shouldBe false

        val second = AppMigrationGate(initialMigrating = true, awaitMigration = awaitMigration)
        second.isMigrating.value shouldBe true
        val secondJob = async { second.await(isLaunch = false) }
        yield()
        second.isMigrating.value shouldBe true

        result.complete(true)
        secondJob.await() shouldBe true
        second.isMigrating.value shouldBe false
    }
}
// KUN <--
