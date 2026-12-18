// SPDX-License-Identifier: Apache-2.0
// KUN -->
package komikun.titlefilter

import androidx.paging.PagingSource
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.interactor.GetExhSavedSearch
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.interactor.ToggleIncognito
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel
import exh.metadata.metadata.RaisedSearchMetadata
import exh.source.ExhPreferences
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import mihon.domain.source.interactor.UpdateMangaFromRemote
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.source.interactor.CountFeedSavedSearchBySourceId
import tachiyomi.domain.source.interactor.DeleteSavedSearchById
import tachiyomi.domain.source.interactor.GetRemoteManga
import tachiyomi.domain.source.interactor.GetSavedSearchById
import tachiyomi.domain.source.interactor.InsertFeedSavedSearch
import tachiyomi.domain.source.interactor.InsertSavedSearch
import tachiyomi.domain.source.interactor.ReorderSavedSearch
import tachiyomi.domain.source.interactor.UpdateSavedSearch
import tachiyomi.domain.source.interactor.UpsertSavedSearch
import tachiyomi.domain.source.repository.SourceRepository
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Duration.Companion.seconds

/**
 * A title-derived browse screen filters its initial listing query once for the source (override
 * before the global rule), keeps it in the listing and toolbar, and sends that query verbatim to
 * paging and later searches.
 */
class BrowseSourceTitleFilterBehaviorTest {

    private val captured = mutableListOf<Triple<Long, String, FilterList>>()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `title derived browse init filters the listing once and paging sends it verbatim`() = runBlocking<Unit> {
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

        val rawTitle = "P [X] Title"
        val source42 = source(42L)
        val source43 = source(43L)

        val sourceOverrideViewModel = browseViewModel(
            source42,
            titleDerived = true,
            titlePreferences = titlePreferences,
            listingQuery = rawTitle,
        )
        waitForSource(sourceOverrideViewModel)
        (sourceOverrideViewModel.state.value.listing as BrowseSourceViewModel.Listing.Search).query shouldBe "P [X]"
        sourceOverrideViewModel.state.value.toolbarQuery shouldBe "P [X]"
        // Paging reads the query the state holds, so an unfiltered or double-filtered listing fails here.
        sourceOverrideViewModel.createSourcePagingSource(
            source42,
            sourceOverrideViewModel.listingQuery(),
            FilterList(),
        )
        captured.last().second shouldBe "P [X]"

        val globalViewModel = browseViewModel(
            source43,
            titleDerived = true,
            titlePreferences = titlePreferences,
            listingQuery = rawTitle,
        )
        waitForSource(globalViewModel)
        // Filtering "P [X] Title" once yields "[X] Title"; filtering it again would yield "Title".
        (globalViewModel.state.value.listing as BrowseSourceViewModel.Listing.Search).query shouldBe "[X] Title"
        globalViewModel.state.value.toolbarQuery shouldBe "[X] Title"
        globalViewModel.createSourcePagingSource(
            source43,
            globalViewModel.listingQuery(),
            FilterList(),
        )
        captured.last().second shouldBe "[X] Title"
    }

    @Test
    fun `manual listing and later search queries are stored verbatim without filtering`() = runBlocking<Unit> {
        val titlePreferences = TitleFilterPreferences(InMemoryPreferenceStore())
        titlePreferences.setGlobalConfig(
            TitleFilterConfig(
                stripLeadingBrackets = true,
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "P")),
            ),
        )
        val rawTitle = "P [X] Title"
        val source43 = source(43L)

        val manual = browseViewModel(
            source43,
            titleDerived = false,
            titlePreferences = titlePreferences,
            listingQuery = rawTitle,
        )
        waitForSource(manual)
        (manual.state.value.listing as BrowseSourceViewModel.Listing.Search).query shouldBe rawTitle
        manual.state.value.toolbarQuery shouldBe rawTitle
        manual.createSourcePagingSource(source43, manual.listingQuery(), FilterList())
        captured.last().second shouldBe rawTitle

        val titleDerived = browseViewModel(
            source43,
            titleDerived = true,
            titlePreferences = titlePreferences,
            listingQuery = rawTitle,
        )
        waitForSource(titleDerived)
        (titleDerived.state.value.listing as BrowseSourceViewModel.Listing.Search).query shouldBe "[X] Title"

        titleDerived.search("P [X] Edited")
        (titleDerived.state.value.listing as BrowseSourceViewModel.Listing.Search).query shouldBe "P [X] Edited"
        titleDerived.state.value.toolbarQuery shouldBe "P [X] Edited"
        titleDerived.createSourcePagingSource(source43, titleDerived.listingQuery(), FilterList())
        captured.last().second shouldBe "P [X] Edited"

        // A filter-only search keeps the existing query without filtering it a second time.
        titleDerived.search(filters = FilterList())
        (titleDerived.state.value.listing as BrowseSourceViewModel.Listing.Search).query shouldBe "P [X] Edited"
        titleDerived.state.value.toolbarQuery shouldBe "P [X] Edited"
        titleDerived.createSourcePagingSource(source43, titleDerived.listingQuery(), FilterList())
        captured.last().second shouldBe "P [X] Edited"
    }

    private suspend fun waitForSource(viewModel: BrowseSourceViewModel) {
        withTimeout(10.seconds) { viewModel.state.first { it.source != null } }
    }

    private fun BrowseSourceViewModel.listingQuery(): String =
        (state.value.listing as BrowseSourceViewModel.Listing.Search).query!!

    private fun source(id: Long) = mockk<Source>(relaxed = true) {
        every { this@mockk.id } returns id
        every { name } returns "Source $id"
        every { getFilterList() } returns FilterList()
    }

    private fun browseViewModel(
        source: Source,
        titleDerived: Boolean,
        titlePreferences: TitleFilterPreferences,
        listingQuery: String = "[group] Title",
    ): BrowseSourceViewModel {
        val store = InMemoryPreferenceStore()
        val pagingSource = mockk<PagingSource<Long, Pair<tachiyomi.domain.manga.model.Manga, RaisedSearchMetadata?>>>(
            relaxed = true,
        )
        val repository = mockk<SourceRepository>(relaxed = true) {
            every { search(any(), any(), any()) } answers {
                captured += Triple(firstArg<Long>(), secondArg<String>(), thirdArg<FilterList>())
                pagingSource
            }
        }
        val getRemoteManga = GetRemoteManga(repository)
        val sourceManager = mockk<SourceManager>(relaxed = true) {
            coEvery { getOrStub(any()) } returns source
        }
        val getIncognitoState = mockk<GetIncognitoState>(relaxed = true) {
            every { subscribe(any()) } returns flowOf(false)
        }
        val getExhSavedSearch = mockk<GetExhSavedSearch>(relaxed = true) {
            every { subscribe(any(), any()) } returns emptyFlow()
        }
        return BrowseSourceViewModel(
            sourceId = source.id,
            listingQuery = listingQuery,
            filtersJson = null,
            savedSearch = null,
            titleDerived = titleDerived,
            appScope = CoroutineScope(Dispatchers.Unconfined),
            sourceManager = sourceManager,
            sourcePreferences = SourcePreferences(store),
            libraryPreferences = LibraryPreferences(store),
            coverCache = mockk<CoverCache>(relaxed = true),
            getRemoteManga = getRemoteManga,
            checkDuplicateLibraryManga = mockk<eu.kanade.domain.manga.interactor.CheckDuplicateLibraryManga>(relaxed = true),
            getCategories = mockk<GetCategories>(relaxed = true),
            setMangaCategories = mockk<SetMangaCategories>(relaxed = true),
            setMangaDefaultChapterFlags = mockk<SetMangaDefaultChapterFlags>(relaxed = true),
            getManga = mockk<GetManga>(relaxed = true),
            updateManga = mockk<UpdateManga>(relaxed = true),
            addTracks = mockk<AddTracks>(relaxed = true),
            getIncognitoState = getIncognitoState,
            updateMangaFromRemote = mockk<UpdateMangaFromRemote>(relaxed = true),
            toggleIncognito = mockk<ToggleIncognito>(relaxed = true),
            extensionManager = mockk<ExtensionManager>(relaxed = true),
            exhPreferences = ExhPreferences(store),
            uiPreferences = UiPreferences(store),
            deleteSavedSearchById = mockk<DeleteSavedSearchById>(relaxed = true),
            insertSavedSearch = mockk<InsertSavedSearch>(relaxed = true),
            getSavedSearchById = mockk<GetSavedSearchById>(relaxed = true),
            updateSavedSearch = mockk<UpdateSavedSearch>(relaxed = true),
            upsertSavedSearch = mockk<UpsertSavedSearch>(relaxed = true),
            countFeedSavedSearchBySourceId = mockk<CountFeedSavedSearchBySourceId>(relaxed = true),
            insertFeedSavedSearch = mockk<InsertFeedSavedSearch>(relaxed = true),
            reorderSavedSearch = mockk<ReorderSavedSearch>(relaxed = true),
            getExhSavedSearch = getExhSavedSearch,
            titleFilterPreferences = titlePreferences,
        )
    }
}
// KUN <--
