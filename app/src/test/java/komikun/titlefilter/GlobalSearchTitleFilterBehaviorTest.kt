// SPDX-License-Identifier: Apache-2.0
// KUN -->
package komikun.titlefilter

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.ui.browse.source.SmartSearchConfig
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchViewModel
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
 * A title-derived global search filters its initial query once (resolving the entry source
 * override), shows that query in state, and sends the visible query verbatim to every source.
 */
class GlobalSearchTitleFilterBehaviorTest {

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a title derived global search filters the initial query once and sends it verbatim to every source`() =
        runBlocking<Unit> {
            val titlePreferences = TitleFilterPreferences(InMemoryPreferenceStore())
            titlePreferences.setGlobalConfig(
                TitleFilterConfig(
                    stripLeadingBrackets = true,
                    patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "P")),
                ),
            )

            val seen = ConcurrentHashMap<Long, String>()
            val sources = listOf(42L, 43L).map { id ->
                RecordingSource(id) { query -> seen[id] = query }
            }
            val model = globalViewModel(
                initialQuery = "P [X] Title",
                titleDerived = true,
                titleFilterSourceId = null,
                sources = sources,
                titlePreferences = titlePreferences,
            )

            // Filtering "P [X] Title" once yields "[X] Title"; filtering it again would yield "Title".
            model.state.value.searchQuery shouldBe "[X] Title"

            withTimeout(10.seconds) {
                model.state.first { it.items.size == 2 && it.progress == 2 }
            }

            seen[42L] shouldBe "[X] Title"
            seen[43L] shouldBe "[X] Title"
        }

    @Test
    fun `a title derived global search resolves the entry source override for every source`() = runBlocking<Unit> {
        val titlePreferences = TitleFilterPreferences(InMemoryPreferenceStore())
        titlePreferences.setGlobalConfig(
            TitleFilterConfig(
                stripLeadingBrackets = true,
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "P")),
            ),
        )
        titlePreferences.setSourceConfig(
            42L,
            TitleFilterConfig(
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.SUFFIX, " Title")),
            ),
        )
        titlePreferences.setSourceOverrideEnabled(42L, true)

        val seen = ConcurrentHashMap<Long, String>()
        val sources = listOf(42L, 43L).map { id ->
            RecordingSource(id) { query -> seen[id] = query }
        }
        val model = globalViewModel(
            initialQuery = "P [X] Title",
            titleDerived = true,
            titleFilterSourceId = 42L,
            sources = sources,
            titlePreferences = titlePreferences,
        )

        model.state.value.searchQuery shouldBe "P [X]"

        withTimeout(10.seconds) {
            model.state.first { it.items.size == 2 && it.progress == 2 }
        }

        // Source 42's override filters the root query once; 43 receives the same visible query verbatim.
        seen[42L] shouldBe "P [X]"
        seen[43L] shouldBe "P [X]"
    }

    @Test
    fun `smart search global search filters with the entry source override not the global filter`() =
        runBlocking<Unit> {
            val titlePreferences = TitleFilterPreferences(InMemoryPreferenceStore())
            titlePreferences.setGlobalConfig(
                TitleFilterConfig(
                    stripLeadingBrackets = true,
                    patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "P")),
                ),
            )
            titlePreferences.setSourceConfig(
                42L,
                TitleFilterConfig(
                    patterns = listOf(TitleFilterPattern(TitleFilterPatternType.SUFFIX, " Title")),
                ),
            )
            titlePreferences.setSourceOverrideEnabled(42L, true)

            val config = SmartSearchConfig(
                origTitle = "P [X] Title",
                origMangaId = 100L,
                origSourceId = 42L,
            )
            val route = SmartSearchTitleFilter.globalSearchRoute(config)
            route.searchQuery shouldBe "P [X] Title"
            route.titleDerived shouldBe true
            route.titleFilterSourceId shouldBe 42L

            val seen = ConcurrentHashMap<Long, String>()
            val sources = listOf(42L, 43L).map { id ->
                RecordingSource(id) { query -> seen[id] = query }
            }
            val model = globalViewModel(
                initialQuery = route.searchQuery,
                titleDerived = route.titleDerived,
                titleFilterSourceId = route.titleFilterSourceId,
                sources = sources,
                titlePreferences = titlePreferences,
            )

            // Source 42's override strips the suffix; the global rules would have stripped "P".
            model.state.value.searchQuery shouldBe "P [X]"

            withTimeout(10.seconds) {
                model.state.first { it.items.size == 2 && it.progress == 2 }
            }
            seen[42L] shouldBe "P [X]"
            seen[43L] shouldBe "P [X]"
        }

    @Test
    fun `a manual global search sends the raw query unchanged`() = runBlocking<Unit> {
        val titlePreferences = TitleFilterPreferences(InMemoryPreferenceStore())
        titlePreferences.setGlobalConfig(
            TitleFilterConfig(
                stripLeadingBrackets = true,
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "P")),
            ),
        )
        val seen = ConcurrentHashMap<Long, String>()
        val sources = listOf(43L).map { id ->
            RecordingSource(id) { query -> seen[id] = query }
        }
        val model = globalViewModel(
            initialQuery = "P [X] Title",
            titleDerived = false,
            titleFilterSourceId = 42L,
            sources = sources,
            titlePreferences = titlePreferences,
        )

        model.state.value.searchQuery shouldBe "P [X] Title"

        withTimeout(10.seconds) {
            model.state.first { it.items.size == 1 && it.progress == 1 }
        }
        seen[43L] shouldBe "P [X] Title"
    }

    @Test
    fun `editing the query sends the new text verbatim to every source`() = runBlocking<Unit> {
        val titlePreferences = TitleFilterPreferences(InMemoryPreferenceStore())
        titlePreferences.setGlobalConfig(
            TitleFilterConfig(
                stripLeadingBrackets = true,
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "P")),
            ),
        )
        val seen = ConcurrentHashMap<Long, String>()
        val sources = listOf(42L, 43L).map { id ->
            RecordingSource(id) { query -> seen[id] = query }
        }
        val model = globalViewModel(
            initialQuery = "P [X] Title",
            titleDerived = true,
            titleFilterSourceId = null,
            sources = sources,
            titlePreferences = titlePreferences,
        )

        withTimeout(10.seconds) {
            model.state.first { it.items.size == 2 && it.progress == 2 }
        }
        seen[42L] shouldBe "[X] Title"
        seen[43L] shouldBe "[X] Title"

        model.updateSearchQuery("P [X] Edited")
        model.state.value.searchQuery shouldBe "P [X] Edited"

        model.search()
        withTimeout(10.seconds) {
            model.state.first { it.searchId == 2 && it.progress == 2 }
        }
        seen[42L] shouldBe "P [X] Edited"
        seen[43L] shouldBe "P [X] Edited"
    }

    private fun globalViewModel(
        initialQuery: String,
        titleDerived: Boolean,
        titleFilterSourceId: Long?,
        sources: List<Source>,
        titlePreferences: TitleFilterPreferences,
    ): GlobalSearchViewModel {
        val preferences = sourcePreferences(sources)
        return GlobalSearchViewModel(
            initialQuery = initialQuery,
            initialExtensionFilter = null,
            initialCategoryId = null,
            titleDerived = titleDerived,
            titleFilterSourceId = titleFilterSourceId,
            sourcePreferences = preferences,
            sourceManager = mockk<SourceManager> {
                coEvery { getVisibleSources() } returns sources
            },
            extensionManager = mockk<ExtensionManager>(relaxed = true),
            networkToLocalManga = mockk<NetworkToLocalManga> {
                coEvery { this@mockk(any<List<Manga>>(), any()) } answers { firstArg() }
            },
            getManga = mockk<GetManga>(relaxed = true),
            preferences = preferences,
            sourceCategoryRepository = mockk<SourceCategoryRepository> {
                every { getCategoriesAsFlow() } returns emptyFlow()
            },
            titleFilterPreferences = titlePreferences,
        )
    }

    private fun sourcePreferences(sources: List<Source>) = mockk<SourcePreferences> {
        every { enabledLanguages } returns preference(sources.map { it.lang }.toSet() + "all")
        // KNS --> the fork's Global Search category scope reads this
        every { sourcesTabSourcesInCategories } returns preference(emptySet<String>())
        // KNS <--
        every { disabledSources } returns preference(emptySet<String>())
        every { pinnedSources } returns preference(sources.map { "${it.id}" }.toSet())
        every { globalSearchFilterState } returns preference(false)
        every { showContentRatingBadge } returns preference(false)
        every { globalSearchPinnedState } returns preference(SourceFilter.PinnedOnly)
    }

    private fun <T> preference(value: T) = mockk<Preference<T>>(relaxed = true) {
        every { get() } returns value
        every { changes() } returns emptyFlow()
    }

    private class RecordingSource(
        override val id: Long,
        private val onQuery: suspend (String) -> Unit,
    ) : Source {
        override val name: String = "Source $id"
        override val lang: String = "en"
        override val supportsLatest: Boolean = false

        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
            onQuery(query)
            return MangasPage(
                listOf(SManga.create().apply { url = "/manga/$id?q=$query" }),
                hasNextPage = false,
            )
        }

        override suspend fun getPopularManga(page: Int): MangasPage = throw UnsupportedOperationException()

        override suspend fun getLatestUpdates(page: Int): MangasPage = throw UnsupportedOperationException()

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate = throw UnsupportedOperationException()

        override suspend fun getPageList(chapter: SChapter): List<Page> = throw UnsupportedOperationException()

        override fun toString() = "$name ($lang) #$id"
    }
}
// KUN <--
