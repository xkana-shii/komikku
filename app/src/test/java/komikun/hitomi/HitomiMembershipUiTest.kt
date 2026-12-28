// SPDX-License-Identifier: Apache-2.0
// KUN -->
package komikun.hitomi

import androidx.lifecycle.viewModelScope
import androidx.paging.AsyncPagingDataDiffer
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import eu.kanade.domain.manga.interactor.CheckDuplicateLibraryManga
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
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import komikun.titlefilter.TitleFilterPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import mihon.domain.source.interactor.UpdateMangaFromRemote
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.interactor.CountFeedSavedSearchBySourceId
import tachiyomi.domain.source.interactor.DeleteSavedSearchById
import tachiyomi.domain.source.interactor.GetRemoteManga
import tachiyomi.domain.source.interactor.GetSavedSearchById
import tachiyomi.domain.source.interactor.InsertFeedSavedSearch
import tachiyomi.domain.source.interactor.InsertSavedSearch
import tachiyomi.domain.source.interactor.ReorderSavedSearch
import tachiyomi.domain.source.interactor.UpdateSavedSearch
import tachiyomi.domain.source.interactor.UpsertSavedSearch
import tachiyomi.domain.source.repository.SourcePagingSource
import tachiyomi.domain.source.repository.SourceRepository
import tachiyomi.domain.source.service.SourceManager
import java.io.File
import kotlin.time.Duration.Companion.seconds

/**
 * Slice D UI-surface guards: browse/feed/global-search/recommends resolve manga membership through
 * the Hitomi-family lookup, while migration search keeps the exact source row.
 *
 * The pager/list wiring is pinned by source guards because collecting [PagingData] needs the
 * paging presenter; the favorite add/remove actions are exercised behaviourally on
 * [BrowseSourceViewModel] with the favorite row the family lookup returns.
 */
class HitomiMembershipUiTest {

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    // KNS -->
    private val viewModels = mutableListOf<BrowseSourceViewModel>()

    // KNS <--
    @AfterEach
    fun tearDown() {
        // KNS -->
        // Work still running here would reach for the Main dispatcher after it's gone, and the error would fail
        // whichever runTest comes next.
        runBlocking { viewModels.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
        viewModels.clear()
        // KNS <--
        Dispatchers.resetMain()
    }

    @Test
    fun `browse source pager resolves membership across the hitomi family and keeps exact by-id usage`() {
        val browse = app("eu/kanade/tachiyomi/ui/browse/source/browse/BrowseSourceViewModel.kt")

        browse shouldContainSource
            """getManga\.subscribeForMembership\(\s*manga\.url\s*,\s*manga\.source\s*,?\s*\)"""
        browse shouldNotContainSource """getManga\.subscribe\("""
        // Hide-in-library filters the resolved membership row, not a StateFlow's initial snapshot.
        browse shouldContainSource """!\(getManga\.awaitForMembership\(manga\.url,\s*manga\.source\)\s*\?:\s*manga\)\.favorite"""
        browse shouldNotContainSource """it\.value\.first\.favorite"""
        // Dialog by-id lookup stays exact; only the URL/source membership lookup is family-aware.
        browse shouldContainSource """getManga\.await\(currentMangaId\)"""
        // Favorite add/remove writes only the row it was handed (the returned favorite row).
        browse shouldContainSource """MangaUpdate\(manga\.id\)"""
    }

    @Test
    fun `feed source feed and recommends resolve membership across the hitomi family`() {
        listOf(
            "eu/kanade/tachiyomi/ui/browse/feed/FeedViewModel.kt",
            "eu/kanade/tachiyomi/ui/browse/source/feed/SourceFeedViewModel.kt",
            "exh/recs/RecommendsViewModel.kt",
        ).forEach { path ->
            val source = app(path)
            source shouldContainSource
                """getManga\.subscribeForMembership\(\s*initialManga\.url\s*,\s*initialManga\.source\s*,?\s*\)"""
            source shouldNotContainSource """getManga\.subscribe\("""
        }

        // Hide-in-library resolves membership before filtering and the card state falls back to
        // the current listing row on null instead of discarding/retaining a stale favorite row.
        listOf(
            "eu/kanade/tachiyomi/ui/browse/feed/FeedViewModel.kt",
            "eu/kanade/tachiyomi/ui/browse/source/feed/SourceFeedViewModel.kt",
        ).forEach { path ->
            val source = app(path)
            source shouldContainSource
                """getManga\.awaitForMembership\(manga\.url,\s*manga\.source\)\s*\?:\s*manga"""
            source shouldNotContainSource """if \(manga == null\) return@collectLatest"""
        }
        listOf(
            "eu/kanade/tachiyomi/ui/browse/feed/FeedViewModel.kt",
            "eu/kanade/tachiyomi/ui/browse/source/feed/SourceFeedViewModel.kt",
            "exh/recs/RecommendsViewModel.kt",
        ).forEach { path ->
            val source = app(path)
            source shouldContainSource """\.map \{ it \?: initialManga \}"""
            source shouldContainSource """membershipFlow\(initialManga\)"""
        }
        val searchFallback = app("eu/kanade/tachiyomi/ui/browse/source/globalsearch/SearchViewModel.kt")
        searchFallback shouldContainSource """subscribeManga\(initialManga\)\.map \{ it \?: initialManga \}"""
        searchFallback shouldContainSource """membershipFlow\(initialManga\)"""
        searchFallback shouldNotContainSource """filterNotNull"""
        app("exh/recs/RecommendsViewModel.kt") shouldNotContainSource """filterNotNull"""
    }

    @Test
    fun `global search resolves membership through an overridable seam and migration search overrides to exact`() {
        val search = app("eu/kanade/tachiyomi/ui/browse/source/globalsearch/SearchViewModel.kt")
        search shouldContainSource """protected\s+val\s+getManga\s*:\s*GetManga"""
        search shouldContainSource
            """protected\s+open\s+fun\s+subscribeManga\(\s*initialManga\s*:\s*Manga\s*,?\s*\)\s*:\s*Flow<Manga\?>\s*=\s*getManga\.subscribeForMembership\(\s*initialManga\.url\s*,\s*initialManga\.source\s*,?\s*\)"""
        search shouldContainSource """produceState\(initialValue\s*=\s*initialManga\)\s*\{[\s\S]*?membershipFlow\(initialManga\)"""
        search shouldNotContainSource """getManga\.subscribe\("""

        val migrate = app("eu/kanade/tachiyomi/ui/browse/migration/search/MigrateSearchViewModel.kt")
        migrate shouldContainSource
            """override\s+fun\s+subscribeManga\(\s*initialManga\s*:\s*Manga\s*,?\s*\)\s*:\s*Flow<Manga\?>\s*=\s*getManga\.subscribe\(\s*initialManga\.url\s*,\s*initialManga\.source\s*,?\s*\)"""
        migrate shouldNotContainSource """subscribeForMembership"""
    }

    @Test
    fun `browse pager shows the family favorite row returned by the membership lookup`() = runBlocking<Unit> {
        val listingRow = Manga.create().copy(
            id = 101L,
            source = HitomiIdentity.SOURCE_IDS.first(),
            favorite = false,
            url = "https://hitomi.la/galleries/12345.html",
        )
        val favoriteRow = Manga.create().copy(
            id = 99L,
            source = HitomiIdentity.SOURCE_IDS[1],
            favorite = true,
            url = "https://hitomi.la/galleries/12345.html",
        )
        val getManga = mockk<GetManga> {
            every {
                subscribeForMembership(listingRow.url, listingRow.source)
            } returns flowOf(favoriteRow)
        }
        val viewModel = browseViewModel(
            getManga = getManga,
            pagingSource = FakeMembershipPagingSource(listingRow to null),
        )
        waitForSource(viewModel)

        val differ = AsyncPagingDataDiffer(
            diffCallback = object : DiffUtil.ItemCallback<PagedManga>() {
                override fun areItemsTheSame(oldItem: PagedManga, newItem: PagedManga): Boolean =
                    oldItem.value.first.id == newItem.value.first.id

                override fun areContentsTheSame(oldItem: PagedManga, newItem: PagedManga): Boolean =
                    oldItem.value == newItem.value
            },
            updateCallback = object : ListUpdateCallback {
                override fun onInserted(position: Int, count: Int) = Unit
                override fun onRemoved(position: Int, count: Int) = Unit
                override fun onMoved(fromPosition: Int, toPosition: Int) = Unit
                override fun onChanged(position: Int, count: Int, payload: Any?) = Unit
            },
            mainDispatcher = Dispatchers.Main.immediate,
        )
        val collectorJob = CoroutineScope(Dispatchers.Default).launch {
            viewModel.mangaPagerFlowFlow.first().collectLatest { pagingData ->
                differ.submitData(pagingData)
            }
        }
        val shown = try {
            val itemFlow = withTimeout(5.seconds) {
                while (true) {
                    val flows = differ.snapshot().filterNotNull()
                    if (flows.isNotEmpty()) return@withTimeout flows.first()
                    delay(10)
                }
                throw IllegalStateException("unreachable")
            }
            // The screen reads each item's StateFlow (collectAsState), which is what activates the
            // membership lookup's stateIn; collect it the same way.
            val resolved = withTimeoutOrNull(5.seconds) {
                itemFlow.first { it.first.id == favoriteRow.id }
            } ?: itemFlow.value
            listOf(resolved.first)
        } finally {
            collectorJob.cancelAndJoin() // KNS
        }
        shown.map { it.id } shouldContainExactly listOf(favoriteRow.id)
        shown.single().favorite shouldBe true
        shown.single().source shouldBe favoriteRow.source
        io.mockk.verify(atLeast = 1) {
            getManga.subscribeForMembership(listingRow.url, listingRow.source)
        }
        io.mockk.verify(exactly = 0) { getManga.subscribe(any(), any()) }
    }

    @Test
    fun `browse item flow follows a favorite to the nonfavorite exact row then falls back to the listing row on null`() =
        runBlocking<Unit> {
            val listingRow = Manga.create().copy(
                id = 101L,
                source = HitomiIdentity.SOURCE_IDS.first(),
                favorite = false,
                url = "https://hitomi.la/galleries/12545.html",
            )
            val favoriteRow = Manga.create().copy(
                id = 99L,
                source = HitomiIdentity.SOURCE_IDS[1],
                favorite = true,
                url = "https://hitomi.la/galleries/12545.html",
            )
            val exactRow = Manga.create().copy(
                id = 102L,
                source = HitomiIdentity.SOURCE_IDS.first(),
                favorite = false,
                url = "https://hitomi.la/galleries/12545.html",
            )
            val membership = MutableStateFlow<Manga?>(favoriteRow)
            val getManga = mockk<GetManga> {
                every {
                    subscribeForMembership(listingRow.url, listingRow.source)
                } returns membership
            }
            val viewModel = browseViewModel(
                getManga = getManga,
                pagingSource = FakeMembershipPagingSource(listingRow to null),
            )
            waitForSource(viewModel)

            val items = collectPagerItems(viewModel) { it.isNotEmpty() }
            val itemFlow = items.single()
            val favorite = withTimeout(5.seconds) { itemFlow.first { it.first.id == favoriteRow.id } }
            favorite.first.favorite shouldBe true
            favorite.first.source shouldBe favoriteRow.source

            membership.value = exactRow
            val unfavorited = withTimeout(5.seconds) { itemFlow.first { it.first.id == exactRow.id } }
            unfavorited.first.favorite shouldBe false
            unfavorited.first.source shouldBe exactRow.source

            membership.value = null
            val fallback = withTimeout(5.seconds) { itemFlow.first { it.first.id == listingRow.id } }
            fallback.first.favorite shouldBe false
        }

    @Test
    fun `browse hide in library filters a foreign language favorite using resolved membership`() =
        runBlocking<Unit> {
            val allSource = HitomiIdentity.SOURCE_IDS.first()
            val hiddenListing = Manga.create().copy(
                id = 101L,
                source = allSource,
                favorite = false,
                url = "https://hitomi.la/galleries/12645.html",
            )
            val visibleListing = Manga.create().copy(
                id = 102L,
                source = allSource,
                favorite = false,
                url = "https://hitomi.la/galleries/12745.html",
            )
            val foreignFavorite = Manga.create().copy(
                id = 99L,
                source = HitomiIdentity.SOURCE_IDS[1],
                favorite = true,
                url = hiddenListing.url,
            )
            val getManga = mockk<GetManga> {
                every {
                    subscribeForMembership(hiddenListing.url, hiddenListing.source)
                } returns flowOf(foreignFavorite)
                every {
                    subscribeForMembership(visibleListing.url, visibleListing.source)
                } returns flowOf(null)
                coEvery { awaitForMembership(hiddenListing.url, hiddenListing.source) } returns foreignFavorite
                coEvery { awaitForMembership(visibleListing.url, visibleListing.source) } returns null
            }
            val viewModel = browseViewModel(
                getManga = getManga,
                pagingSource = FakeMembershipPagingSource(
                    hiddenListing to null,
                    visibleListing to null,
                ),
                hideInLibraryItems = true,
            )
            waitForSource(viewModel)

            val items = collectPagerItems(viewModel) {
                it.size == 1 && it.single().value.first.id == visibleListing.id
            }
            items.map { it.value.first.id } shouldContainExactly listOf(visibleListing.id)
            coVerify(atLeast = 1) {
                getManga.awaitForMembership(hiddenListing.url, hiddenListing.source)
            }
        }

    @Test
    fun `removing a family favorite clears only the returned favorite row`() = runBlocking<Unit> {
        val favoriteRow = Manga.create().copy(
            id = 99L,
            source = HitomiIdentity.SOURCE_IDS[1],
            favorite = true,
            url = "https://hitomi.la/galleries/12345.html",
        )
        val updateSlot = slot<MangaUpdate>()
        val updateManga = mockk<UpdateManga> {
            coEvery { await(capture(updateSlot)) } returns true
        }
        val viewModel = browseViewModel(updateManga = updateManga)
        waitForSource(viewModel)

        viewModel.changeMangaFavorite(favoriteRow)

        coVerify(timeout = 5_000) { updateManga.await(any()) }
        coVerify(exactly = 1) { updateManga.await(any()) }
        updateSlot.captured.id shouldBe favoriteRow.id
        updateSlot.captured.favorite shouldBe false
        updateSlot.captured.dateAdded shouldBe null
    }

    @Test
    fun `adding a listing row with no family favorite favorites that listing row`() = runBlocking<Unit> {
        val listingRow = Manga.create().copy(
            id = 101L,
            source = HitomiIdentity.SOURCE_IDS.first(),
            favorite = false,
            url = "https://hitomi.la/galleries/67890.html",
        )
        val updateSlot = slot<MangaUpdate>()
        val updateManga = mockk<UpdateManga> {
            coEvery { await(capture(updateSlot)) } returns true
        }
        val setMangaCategories = mockk<SetMangaCategories>(relaxed = true)
        val viewModel = browseViewModel(
            updateManga = updateManga,
            setMangaCategories = setMangaCategories,
        )
        waitForSource(viewModel)

        viewModel.addFavorite(listingRow)

        coVerify(timeout = 5_000) { updateManga.await(any()) }
        coVerify(exactly = 1) { updateManga.await(any()) }
        updateSlot.captured.id shouldBe listingRow.id
        updateSlot.captured.favorite shouldBe true
        (updateSlot.captured.dateAdded != null) shouldBe true
        coVerify(timeout = 5_000) { setMangaCategories.await(listingRow.id, emptyList()) }
    }

    @Test
    fun `removing one chosen family favorite leaves the other family favorite row untouched`() = runBlocking<Unit> {
        val otherFavoriteId = 200L
        val chosenFavorite = Manga.create().copy(
            id = 99L,
            source = HitomiIdentity.SOURCE_IDS[1],
            favorite = true,
            url = "https://hitomi.la/galleries/12345.html",
        )
        val updates = mutableListOf<MangaUpdate>()
        val updateManga = mockk<UpdateManga> {
            coEvery { await(any()) } coAnswers {
                updates += firstArg<MangaUpdate>()
                true
            }
        }
        val viewModel = browseViewModel(updateManga = updateManga)
        waitForSource(viewModel)

        viewModel.changeMangaFavorite(chosenFavorite)

        coVerify(timeout = 5_000) { updateManga.await(any()) }
        updates.map { it.id } shouldContainExactly listOf(chosenFavorite.id)
        updates.none { it.id == otherFavoriteId } shouldBe true
    }

    private suspend fun waitForSource(viewModel: BrowseSourceViewModel) {
        withTimeout(10.seconds) { viewModel.state.first { it.source != null } }
    }

    private suspend fun collectPagerItems(
        viewModel: BrowseSourceViewModel,
        awaitItems: (List<PagedManga>) -> Boolean,
    ): List<PagedManga> {
        val differ = AsyncPagingDataDiffer(
            diffCallback = object : DiffUtil.ItemCallback<PagedManga>() {
                override fun areItemsTheSame(oldItem: PagedManga, newItem: PagedManga): Boolean =
                    oldItem.value.first.id == newItem.value.first.id

                override fun areContentsTheSame(oldItem: PagedManga, newItem: PagedManga): Boolean =
                    oldItem.value == newItem.value
            },
            updateCallback = object : ListUpdateCallback {
                override fun onInserted(position: Int, count: Int) = Unit
                override fun onRemoved(position: Int, count: Int) = Unit
                override fun onMoved(fromPosition: Int, toPosition: Int) = Unit
                override fun onChanged(position: Int, count: Int, payload: Any?) = Unit
            },
            mainDispatcher = Dispatchers.Main.immediate,
        )
        val collectorJob = CoroutineScope(Dispatchers.Default).launch {
            viewModel.mangaPagerFlowFlow.first().collectLatest { pagingData ->
                differ.submitData(pagingData)
            }
        }
        return try {
            withTimeout(5.seconds) {
                while (true) {
                    val flows = differ.snapshot().filterNotNull()
                    if (awaitItems(flows)) return@withTimeout flows
                    delay(10)
                }
                @Suppress("UNREACHABLE_CODE")
                error("unreachable")
            }
        } finally {
            collectorJob.cancelAndJoin() // KNS
        }
    }

    private fun source(id: Long) = mockk<Source>(relaxed = true) {
        every { this@mockk.id } returns id
        every { name } returns "Source $id"
        every { getFilterList() } returns FilterList()
    }

    private fun browseViewModel(
        updateManga: UpdateManga = mockk(relaxed = true),
        setMangaCategories: SetMangaCategories = mockk(relaxed = true),
        getManga: GetManga = mockk(relaxed = true),
        pagingSource: SourcePagingSource? = null,
        hideInLibraryItems: Boolean = false,
    ): BrowseSourceViewModel {
        val store = InMemoryPreferenceStore()
        SourcePreferences(store).hideInLibraryItems.set(hideInLibraryItems)
        val source = source(HitomiIdentity.SOURCE_IDS.first())
        val repository = mockk<SourceRepository>(relaxed = true)
        val sourceManager = mockk<SourceManager>(relaxed = true) {
            coEvery { getOrStub(any()) } returns source
        }
        val getIncognitoState = mockk<GetIncognitoState>(relaxed = true) {
            every { subscribe(any()) } returns flowOf(false)
        }
        val getExhSavedSearch = mockk<GetExhSavedSearch>(relaxed = true) {
            every { subscribe(any(), any()) } returns emptyFlow()
        }
        val getCategories = mockk<GetCategories>(relaxed = true) {
            every { subscribe() } returns flowOf(emptyList())
        }
        val getRemoteManga = GetRemoteManga(repository)
        val sourceId = source.id
        val viewModel = object : BrowseSourceViewModel(
            sourceId = sourceId,
            listingQuery = null,
            filtersJson = null,
            savedSearch = null,
            titleDerived = false,
            appScope = CoroutineScope(Dispatchers.Unconfined),
            sourceManager = sourceManager,
            sourcePreferences = SourcePreferences(store),
            libraryPreferences = LibraryPreferences(store),
            coverCache = mockk<CoverCache>(relaxed = true),
            getRemoteManga = getRemoteManga,
            checkDuplicateLibraryManga = mockk<CheckDuplicateLibraryManga>(relaxed = true),
            getCategories = getCategories,
            setMangaCategories = setMangaCategories,
            setMangaDefaultChapterFlags = mockk<SetMangaDefaultChapterFlags>(relaxed = true),
            getManga = getManga,
            updateManga = updateManga,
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
            titleFilterPreferences = TitleFilterPreferences(store),
        ) {
            override fun createSourcePagingSource(
                source: Source,
                query: String,
                filters: FilterList,
            ): SourcePagingSource = pagingSource ?: getRemoteManga(sourceId, query, filters)
        }
        // KNS -->
        viewModels += viewModel
        return viewModel
        // KNS <--
    }

    private class FakeMembershipPagingSource(
        private vararg val rows: Pair<Manga, RaisedSearchMetadata?>,
    ) : PagingSource<Long, Pair<Manga, RaisedSearchMetadata?>>() {
        override suspend fun load(
            params: LoadParams<Long>,
        ): LoadResult<Long, Pair<Manga, RaisedSearchMetadata?>> =
            LoadResult.Page(rows.toList(), prevKey = null, nextKey = null)

        override fun getRefreshKey(
            state: PagingState<Long, Pair<Manga, RaisedSearchMetadata?>>,
        ): Long? = null
    }

    private fun app(path: String): String = File("src/main/java/$path").readText()
}

private typealias PagedManga = StateFlow<Pair<Manga, RaisedSearchMetadata?>>

private infix fun String.shouldContainSource(pattern: String) {
    if (!Regex(pattern).containsMatchIn(this)) {
        fail("expected the source to contain /$pattern/")
    }
}

private infix fun String.shouldNotContainSource(pattern: String) {
    if (Regex(pattern).containsMatchIn(this)) {
        fail("expected the source not to contain /$pattern/")
    }
}
// KUN <--
