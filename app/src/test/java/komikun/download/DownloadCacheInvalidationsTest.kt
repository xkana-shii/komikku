package komikun.download

import eu.kanade.tachiyomi.data.download.DownloadCacheInvalidations
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class DownloadCacheInvalidationsTest {

    @Test
    fun `a new subscriber receives an initial invalidation`() = runTest {
        val invalidations = DownloadCacheInvalidations(backgroundScope)
        var emissions = 0
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            invalidations.changes.collect { emissions++ }
        }
        runCurrent()

        emissions shouldBe 1
        job.cancel()
    }

    @Test
    fun `a burst of notifications while a consumer is busy coalesces but leaves a fresh invalidation pending`() = runTest {
        val invalidations = DownloadCacheInvalidations(backgroundScope)
        var emissions = 0
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            invalidations.changes.collect {
                emissions++
                if (emissions == 1) {
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                }
            }
        }
        runCurrent()
        firstStarted.isCompleted shouldBe true

        // Notifications arrive faster than the blocked consumer can process them.
        repeat(1_000) { invalidations.notifyChanges() }
        runCurrent()
        emissions shouldBe 1

        releaseFirst.complete(Unit)
        runCurrent()
        // Initial invalidation, the one that was handed to the waiting upstream, and one coalesced
        // follow-up — not one recompute per notification.
        emissions shouldBe 3

        // A later notification is still delivered: coalescing did not strand the pending slot.
        invalidations.notifyChanges()
        runCurrent()
        emissions shouldBe 4
        job.cancel()
    }

    @Test
    fun `a late subscriber receives the latest invalidation without another notification`() = runTest {
        val invalidations = DownloadCacheInvalidations(backgroundScope)
        var firstEmissions = 0
        val first = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            invalidations.changes.collect { firstEmissions++ }
        }
        runCurrent()
        firstEmissions shouldBe 1
        invalidations.notifyChanges()
        runCurrent()
        firstEmissions shouldBe 2

        var lateEmissions = 0
        val late = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            invalidations.changes.collect { lateEmissions++ }
        }
        runCurrent()
        lateEmissions shouldBe 1

        first.cancel()
        late.cancel()
    }

    @Test
    fun `a notification sent before any subscriber is delivered when the first subscriber arrives`() = runTest {
        val invalidations = DownloadCacheInvalidations(backgroundScope)
        // No collector exists yet, so the notifications wait in the conflated slot.
        repeat(3) { invalidations.notifyChanges() }

        var emissions = 0
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            invalidations.changes.collect { emissions++ }
        }
        runCurrent()
        // The initial invalidation plus one coalesced pending invalidation; the pending slot was
        // not lost while the cache had no subscriber.
        emissions shouldBe 2

        invalidations.notifyChanges()
        runCurrent()
        emissions shouldBe 3
        job.cancel()
    }
}
