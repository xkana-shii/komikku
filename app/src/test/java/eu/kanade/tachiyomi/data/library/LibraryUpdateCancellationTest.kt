// KUN -->
package eu.kanade.tachiyomi.data.library

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test
import java.io.IOException

class LibraryUpdateCancellationTest {

    @Test
    fun `cancellation classification follows the coroutine's actual active state`() = runBlocking {
        // An active worker's extension-thrown CancellationException is an error, not cancellation.
        currentCoroutineContext().isActive shouldBe true
        isLibraryUpdateCancellation(
            CancellationException("extension timeout"),
            currentCoroutineContext().isActive,
        ) shouldBe false

        var cancelledInsideCancelledCoroutine: Boolean? = null
        val job = launch {
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                cancelledInsideCancelledCoroutine = isLibraryUpdateCancellation(
                    e,
                    currentCoroutineContext().isActive,
                )
            }
        }
        yield()
        job.cancelAndJoin()
        // Our own cancellation sees an inactive coroutine and is classified as cancellation.
        currentCoroutineContext().isActive shouldBe true
        cancelledInsideCancelledCoroutine shouldBe true
    }

    @Test
    fun `other failures are never treated as cancellation`() {
        isLibraryUpdateCancellation(IOException("offline"), isActive = true) shouldBe false
        isLibraryUpdateCancellation(IOException("offline"), isActive = false) shouldBe false
    }
}
// KUN <--
