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
import kotlin.time.Duration.Companion.seconds

/**
 * The tracker search screen applies the same per-source/global title filter to a search query and
 * leaves tracker-specific `id:`/`my:` queries untouched.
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
    fun `tracker search applies the source override, the global filter and keeps tracker prefixes`(): Unit = runBlocking<Unit> {
        val queries = mutableListOf<String>()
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

        fun viewModel(sourceId: Long?) = TrackerSearchViewModel(
            mangaId = 1L,
            currentUrl = null,
            initialQuery = "",
            trackerId = TRACKER_ID,
            sourceId = sourceId,
            appScope = CoroutineScope(Dispatchers.Unconfined),
            trackerManager = manager,
            titleFilterPreferences = preferences,
        )

        val withOverride = viewModel(42L)
        withOverride.trackingSearch("[group] Title (Local)")
        withTimeout(10.seconds) { withOverride.state.first { it.queryResult != null } }
        queries.last() shouldBe "[group] Title"

        val withoutOverride = viewModel(7L)
        withoutOverride.trackingSearch("[group] Title (Local)")
        withTimeout(10.seconds) { withoutOverride.state.first { it.queryResult != null } }
        queries.last() shouldBe "Title (Local)"

        val prefixQuery = viewModel(42L)
        prefixQuery.trackingSearch("id:123")
        withTimeout(10.seconds) { prefixQuery.state.first { it.queryResult != null } }
        queries.last() shouldBe "id:123"
    }

    private companion object {
        const val TRACKER_ID = 1L
    }
}
// KUN <--
