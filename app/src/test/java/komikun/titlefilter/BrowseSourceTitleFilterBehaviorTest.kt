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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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

/**
 * The browse screen's paging source applies the title filter only for a title-derived listing and
 * resolves the source's own override before the global rule.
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
    fun `title derived browse search filters per source and a manual listing is not filtered`() {
        val titlePreferences = TitleFilterPreferences(InMemoryPreferenceStore())
        titlePreferences.setGlobalConfig(
            TitleFilterConfig(
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "Global ")),
            ),
        )
        titlePreferences.setSourceConfig(
            42L,
            TitleFilterConfig(
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.SUFFIX, " (Local)")),
            ),
        )
        titlePreferences.setSourceOverrideEnabled(42L, true)

        val source42 = source(42L)
        val source43 = source(43L)
        val titleDerived = browseViewModel(source42, titleDerived = true, titlePreferences = titlePreferences)

        titleDerived.createSourcePagingSource(source42, "Global Title (Local)", FilterList())
        captured.last().second shouldBe "Global Title"

        titleDerived.createSourcePagingSource(source43, "Global Title (Local)", FilterList())
        captured.last().second shouldBe "Title (Local)"

        val manual = browseViewModel(source42, titleDerived = false, titlePreferences = titlePreferences)
        manual.createSourcePagingSource(source42, "Global Title (Local)", FilterList())
        captured.last().second shouldBe "Global Title (Local)"
    }

    private fun source(id: Long) = mockk<Source>(relaxed = true) {
        every { this@mockk.id } returns id
        every { name } returns "Source $id"
        every { getFilterList() } returns FilterList()
    }

    private fun browseViewModel(
        source: Source,
        titleDerived: Boolean,
        titlePreferences: TitleFilterPreferences,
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
            listingQuery = "[group] Title",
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
