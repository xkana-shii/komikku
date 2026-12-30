// SPDX-License-Identifier: Apache-2.0
// KUN -->
package komikun.titlefilter

import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.ui.manga.track.TrackerSearchViewModel
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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

/**
 * The tracker search screen applies the title filter once to its initial query (leaving
 * tracker-specific `id:`/`my:` queries untouched), and later searches are sent verbatim.
 */
class TrackerSearchFilterBehaviorTest {

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun preferences(): TitleFilterPreferences {
        val preferences = TitleFilterPreferences(InMemoryPreferenceStore())
        preferences.setGlobalConfig(
            TitleFilterConfig(
                stripLeadingBrackets = true,
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "id:")),
            ),
        )
        preferences.setSourceConfig(
            42L,
            TitleFilterConfig(
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.SUFFIX, " (Local)")),
            ),
        )
        preferences.setSourceOverrideEnabled(42L, true)
        return preferences
    }

    @Test
    fun `a non blank initial query is filtered once and later searches are sent verbatim`(): Unit = runBlocking<Unit> {
        val preferences = TitleFilterPreferences(InMemoryPreferenceStore())
        preferences.setGlobalConfig(
            TitleFilterConfig(
                stripLeadingBrackets = true,
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "P")),
            ),
        )
        val queries = CopyOnWriteArrayList<String>()
        val tracker = mockk<BaseTracker>(relaxed = true) {
            every { supportsPrivateTracking } returns false
            coEvery { search(any()) } answers {
                queries += firstArg<String>()
                emptyList()
            }
        }
        val manager = mockk<TrackerManager> {
            every { get(TRACKER_ID) } returns tracker
        }

        val viewModel = TrackerSearchViewModel(
            mangaId = 1L,
            currentUrl = null,
            initialQuery = "P [X] Title",
            trackerId = TRACKER_ID,
            sourceId = 7L,
            appScope = CoroutineScope(Dispatchers.Unconfined),
            trackerManager = manager,
            titleFilterPreferences = preferences,
            getManga = mockk(relaxed = true),
        )

        viewModel.initialSearchQuery shouldBe "[X] Title"
        withTimeout(10.seconds) { viewModel.state.first { it.queryResult != null } }
        queries.toList() shouldBe listOf("[X] Title")

        // The screen starts with the filtered text and dispatches it unchanged: it must not be filtered again.
        viewModel.trackingSearch(viewModel.initialSearchQuery)
        awaitQueryCount(queries, 2)
        queries.toList().last() shouldBe "[X] Title"

        // Manual searches are sent verbatim by the view model.
        viewModel.trackingSearch("P [X] Edited")
        awaitQueryCount(queries, 3)
        queries.toList().last() shouldBe "P [X] Edited"

        viewModel.trackingSearch("id:123")
        awaitQueryCount(queries, 4)
        queries.toList().last() shouldBe "id:123"

        viewModel.trackingSearch("my:123")
        awaitQueryCount(queries, 5)
        queries.toList().last() shouldBe "my:123"
    }

    @Test
    fun `the initial tracker query resolves the source override and leaves tracker prefixes untouched`(): Unit =
        runBlocking<Unit> {
            val queries = CopyOnWriteArrayList<String>()
            val tracker = mockk<BaseTracker>(relaxed = true) {
                every { supportsPrivateTracking } returns false
                coEvery { search(any()) } answers {
                    queries += firstArg<String>()
                    emptyList()
                }
            }
            val manager = mockk<TrackerManager> {
                every { get(TRACKER_ID) } returns tracker
            }
            val preferences = preferences()

            fun viewModel(initialQuery: String, sourceId: Long?) = TrackerSearchViewModel(
                mangaId = 1L,
                currentUrl = null,
                initialQuery = initialQuery,
                trackerId = TRACKER_ID,
                sourceId = sourceId,
                appScope = CoroutineScope(Dispatchers.Unconfined),
                trackerManager = manager,
                titleFilterPreferences = preferences,
                getManga = mockk(relaxed = true),
            )

            val withOverride = viewModel("[group] Title (Local)", 42L)
            withOverride.initialSearchQuery shouldBe "[group] Title"
            withTimeout(10.seconds) { withOverride.state.first { it.queryResult != null } }
            queries.toList().last() shouldBe "[group] Title"

            val withoutOverride = viewModel("[group] Title (Local)", 7L)
            withoutOverride.initialSearchQuery shouldBe "Title (Local)"
            withTimeout(10.seconds) { withoutOverride.state.first { it.queryResult != null } }
            queries.toList().last() shouldBe "Title (Local)"

            val prefixQuery = viewModel("id:123", 42L)
            prefixQuery.initialSearchQuery shouldBe "id:123"
            withTimeout(10.seconds) { prefixQuery.state.first { it.queryResult != null } }
            queries.toList().last() shouldBe "id:123"
        }

    private suspend fun awaitQueryCount(queries: List<String>, count: Int) {
        withTimeout(10.seconds) {
            while (queries.size < count) delay(10)
        }
    }

    private companion object {
        const val TRACKER_ID = 1L
    }
}
// KUN <--
