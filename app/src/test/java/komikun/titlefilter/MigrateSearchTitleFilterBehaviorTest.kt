// SPDX-License-Identifier: Apache-2.0
// KUN -->
package komikun.titlefilter

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.ui.browse.migration.search.MigrateSearchViewModel
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SourceFilter
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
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
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.source.service.SourceManager
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

/**
 * A migration search filters its initial query once for the entry source and sends that visible
 * query verbatim to every migration source, so no target source filters it again.
 */
class MigrateSearchTitleFilterBehaviorTest {

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `migrate search filters the raw title once and sends it verbatim to every target source`() =
        runBlocking<Unit> {
            val titlePreferences = TitleFilterPreferences(InMemoryPreferenceStore())
            titlePreferences.setGlobalConfig(
                TitleFilterConfig(
                    stripLeadingBrackets = true,
                    patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "P")),
                ),
            )
            titlePreferences.setSourceConfig(
                OVERRIDE_TARGET_ID,
                TitleFilterConfig(
                    patterns = listOf(TitleFilterPattern(TitleFilterPatternType.SUFFIX, " Title")),
                ),
            )
            titlePreferences.setSourceOverrideEnabled(OVERRIDE_TARGET_ID, true)

            val seen = ConcurrentHashMap<Long, String>()
            val model = migrateViewModel(titlePreferences, seen)

            val loaded = withTimeout(10.seconds) { model.state.first { it.from != null } }
            // The global rules filter "P [X] Title" once to "[X] Title"; a second pass would yield "Title".
            loaded.searchQuery shouldBe "[X] Title"

            withTimeout(10.seconds) {
                model.state.first { it.items.size == 2 && it.progress == 2 }
            }
            // Target 20 would strip the suffix and target 21 would strip the prefix, if either filtered again.
            seen[OVERRIDE_TARGET_ID] shouldBe "[X] Title"
            seen[GLOBAL_TARGET_ID] shouldBe "[X] Title"
        }

    @Test
    fun `migrate search resolves the entry source override and sends it verbatim to every target source`() =
        runBlocking<Unit> {
            val titlePreferences = TitleFilterPreferences(InMemoryPreferenceStore())
            titlePreferences.setGlobalConfig(
                TitleFilterConfig(
                    stripLeadingBrackets = true,
                    patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "P")),
                ),
            )
            titlePreferences.setSourceConfig(
                ENTRY_SOURCE_ID,
                TitleFilterConfig(
                    patterns = listOf(TitleFilterPattern(TitleFilterPatternType.SUFFIX, " Title")),
                ),
            )
            titlePreferences.setSourceOverrideEnabled(ENTRY_SOURCE_ID, true)
            titlePreferences.setSourceConfig(
                OVERRIDE_TARGET_ID,
                TitleFilterConfig(
                    stripLeadingBrackets = true,
                    patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "P")),
                ),
            )
            titlePreferences.setSourceOverrideEnabled(OVERRIDE_TARGET_ID, true)

            val seen = ConcurrentHashMap<Long, String>()
            val model = migrateViewModel(titlePreferences, seen)

            val loaded = withTimeout(10.seconds) { model.state.first { it.from != null } }
            loaded.searchQuery shouldBe "P [X]"

            withTimeout(10.seconds) {
                model.state.first { it.items.size == 2 && it.progress == 2 }
            }
            seen[OVERRIDE_TARGET_ID] shouldBe "P [X]"
            seen[GLOBAL_TARGET_ID] shouldBe "P [X]"
        }

    private fun migrateViewModel(
        titlePreferences: TitleFilterPreferences,
        seen: ConcurrentHashMap<Long, String>,
    ): MigrateSearchViewModel {
        val overrideTarget = recordingSource(OVERRIDE_TARGET_ID) { query ->
            seen[OVERRIDE_TARGET_ID] = query
        }
        val globalTarget = recordingSource(GLOBAL_TARGET_ID) { query ->
            seen[GLOBAL_TARGET_ID] = query
        }
        val sourceManager = mockk<SourceManager> {
            coEvery { get(OVERRIDE_TARGET_ID) } returns overrideTarget
            coEvery { get(GLOBAL_TARGET_ID) } returns globalTarget
        }
        val manga = Manga.create().copy(
            id = 1L,
            source = ENTRY_SOURCE_ID,
            url = "/manga/1",
            ogTitle = "P [X] Title",
        )
        val preferences = sourcePreferences(listOf(OVERRIDE_TARGET_ID, GLOBAL_TARGET_ID))
        return MigrateSearchViewModel(
            mangaId = manga.id,
            sourcePreferences = preferences,
            extensionManager = mockk<ExtensionManager>(relaxed = true),
            networkToLocalManga = mockk<NetworkToLocalManga> {
                coEvery { this@mockk(any<List<Manga>>(), any()) } answers { firstArg() }
            },
            getManga = mockk<GetManga> {
                coEvery { await(manga.id) } returns manga
            },
            preferences = preferences,
            sourceManager = sourceManager,
            sourceCategoryRepository = mockk<SourceCategoryRepository> {
                every { getCategoriesAsFlow() } returns emptyFlow()
            },
            titleFilterPreferences = titlePreferences,
        )
    }

    private fun sourcePreferences(migrationSourceIds: List<Long>) = mockk<SourcePreferences> {
        every { enabledLanguages } returns preference(setOf("all", "en"))
        // KNS --> the fork's Global Search category scope reads this
        every { sourcesTabSourcesInCategories } returns preference(emptySet<String>())
        // KNS <--
        every { disabledSources } returns preference(emptySet<String>())
        every { pinnedSources } returns preference(emptySet<String>())
        every { migrationSources } returns preference(migrationSourceIds)
        every { globalSearchFilterState } returns preference(false)
        every { showContentRatingBadge } returns preference(false)
        every { globalSearchPinnedState } returns preference(SourceFilter.PinnedOnly)
    }

    private fun <T> preference(value: T) = mockk<Preference<T>>(relaxed = true) {
        every { get() } returns value
        every { changes() } returns emptyFlow()
    }

    private fun recordingSource(id: Long, onQuery: suspend (String) -> Unit): Source =
        mockk<Source>(relaxed = true) {
            every { this@mockk.id } returns id
            every { name } returns "Source $id"
            every { lang } returns "en"
            every { getFilterList() } returns FilterList()
            coEvery { getSearchManga(any(), any(), any()) } coAnswers {
                onQuery(secondArg<String>())
                MangasPage(emptyList(), false)
            }
        }

    private companion object {
        const val ENTRY_SOURCE_ID = 10L
        const val OVERRIDE_TARGET_ID = 20L
        const val GLOBAL_TARGET_ID = 21L
    }
}
// KUN <--
