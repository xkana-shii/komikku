package eu.kanade.tachiyomi.ui.webview

import eu.kanade.tachiyomi.source.online.HttpSource
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

class WebViewViewModelTest {

    @BeforeEach
    fun setUp() {
        // viewModelScope runs on the main dispatcher
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a source whose headers throw an Error opens the page without them`() = runBlocking<Unit> {
        // Like an extension calling TODO() in headersBuilder()
        val error = NotImplementedError("headers")
        val source = mockk<HttpSource> { every { headers } throws error }

        val model = WebViewViewModel(
            sourceId = SOURCE_ID,
            sourceManager = mockk { coEvery { get(SOURCE_ID) } returns source },
            network = mockk(),
        )

        val headers = withTimeout(10.seconds) { model.headers.first { it != null } }
        headers shouldBe emptyMap<String, String>()
    }

    private companion object {
        const val SOURCE_ID = 1L
    }
}
