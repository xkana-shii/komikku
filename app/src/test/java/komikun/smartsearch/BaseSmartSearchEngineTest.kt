package komikun.smartsearch

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import mihon.feature.migration.list.search.BaseSmartSearchEngine
import org.junit.jupiter.api.Test
import java.io.IOException

class BaseSmartSearchEngineTest {

    private class TestEngine : BaseSmartSearchEngine<String>() {
        override fun getKey(result: String): String = result
        override fun getTitles(result: String): List<String> = listOf(result)

        suspend fun searchDeep(titles: List<String>, action: suspend (String) -> List<String>): String? =
            deepSearch(action, titles)
    }

    private val engine = TestEngine()

    @Test
    fun `an exception on one alt title query falls back to the remaining queries`() = runTest {
        val result = engine.searchDeep(listOf("Failing Title", "Working Title")) { query ->
            if (query == "Failing Title") throw IOException("HTTP 429")
            if (query == "Working Title") listOf("Working Title") else emptyList()
        }

        result shouldBe "Working Title"
    }

    @Test
    fun `an Error thrown by a search query propagates`() = runTest {
        shouldThrow<NotImplementedError> {
            engine.searchDeep(listOf("Failing Title", "Working Title")) { query ->
                if (query == "Failing Title") throw NotImplementedError("search")
                listOf("Working Title")
            }
        }
    }

    @Test
    fun `cancelling the caller propagates CancellationException`() = runTest {
        val started = CompletableDeferred<Unit>()
        var caughtCancellation = false
        val job = launch {
            try {
                engine.searchDeep(listOf("One", "Two")) {
                    started.complete(Unit)
                    awaitCancellation()
                }
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }

        started.await()
        job.cancelAndJoin()
        job.isCancelled shouldBe true
        caughtCancellation shouldBe true
    }
}
