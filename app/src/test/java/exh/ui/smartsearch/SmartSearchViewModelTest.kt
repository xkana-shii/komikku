package exh.ui.smartsearch

import android.util.Log
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.ui.browse.source.SmartSearchConfig
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import komikun.titlefilter.TitleFilterConfig
import komikun.titlefilter.TitleFilterPattern
import komikun.titlefilter.TitleFilterPatternType
import komikun.titlefilter.TitleFilterPreferences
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
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

class SmartSearchViewModelTest {

    @BeforeEach
    fun setUp() {
        // The view model scope runs on the main dispatcher
        Dispatchers.setMain(UnconfinedTestDispatcher())
        // XLog isn't set up in unit tests, so logging the source's Error falls back to android.util.Log
        mockkStatic(Log::class)
        every { Log.getStackTraceString(any()) } returns ""
        every { Log.println(any(), any(), any()) } returns 0
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
        Dispatchers.resetMain()
    }

    @Test
    fun `a search that throws an Error shows as failed and is logged`() = runBlocking<Unit> {
        val source = mockk<Source> {
            every { id } returns SOURCE_ID
            every { name } returns "Source"
            every { lang } returns "en"
            every { getFilterList() } returns FilterList()
            // Like an extension calling TODO()
            coEvery { getSearchManga(any(), any(), any()) } throws NotImplementedError("search")
        }

        val model = SmartSearchViewModel(
            sourceId = SOURCE_ID,
            config = SmartSearchConfig("Some title"),
            networkToLocalManga = mockk(),
            sourceManager = mockk { coEvery { getOrStub(SOURCE_ID) } returns source },
            titleFilterPreferences = TitleFilterPreferences(InMemoryPreferenceStore()),
        )

        withTimeout(10.seconds) { model.state.first { it != null } } shouldBe
            SmartSearchViewModel.SearchResults.Error
        verify { Log.println(Log.ERROR, any(), match { it.startsWith("Smart search failed in ") }) }
    }

    @Test
    fun `smart search filters the raw title with the origin source override not the target source`() = runBlocking<Unit> {
        val preferences = TitleFilterPreferences(InMemoryPreferenceStore())
        preferences.setGlobalConfig(TitleFilterConfig(stripLeadingBrackets = true))
        preferences.setSourceConfig(
            ORIGIN_SOURCE_ID,
            TitleFilterConfig(
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "Noise ")),
            ),
        )
        preferences.setSourceOverrideEnabled(ORIGIN_SOURCE_ID, true)
        preferences.setSourceConfig(
            SOURCE_ID,
            TitleFilterConfig(
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.SUFFIX, " Title")),
            ),
        )
        preferences.setSourceOverrideEnabled(SOURCE_ID, true)

        val queries = CopyOnWriteArrayList<String>()
        val source = mockk<Source> {
            every { id } returns SOURCE_ID
            every { name } returns "Target source"
            every { lang } returns "en"
            every { getFilterList() } returns FilterList()
            coEvery { getSearchManga(any(), any(), any()) } answers {
                queries += secondArg<String>()
                MangasPage(emptyList(), false)
            }
        }

        val model = SmartSearchViewModel(
            sourceId = SOURCE_ID,
            config = SmartSearchConfig(
                origTitle = "Noise Raw Title",
                origMangaId = 77L,
                origSourceId = ORIGIN_SOURCE_ID,
            ),
            networkToLocalManga = mockk(),
            sourceManager = mockk { coEvery { getOrStub(SOURCE_ID) } returns source },
            titleFilterPreferences = preferences,
        )

        // The origin override strips the noise prefix; the target override would strip " Title".
        model.searchTitle shouldBe "Raw Title"
        withTimeout(10.seconds) { model.state.first { it != null } } shouldBe
            SmartSearchViewModel.SearchResults.NotFound
        queries.contains("raw title") shouldBe true
        queries.none { it.contains("noise") } shouldBe true
    }

    private companion object {
        const val SOURCE_ID = 1L
        const val ORIGIN_SOURCE_ID = 42L
    }
}
