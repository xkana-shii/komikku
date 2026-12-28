// SPDX-License-Identifier: Apache-2.0
// KUN -->
package komikun.hitomi

import androidx.lifecycle.viewModelScope
import eu.kanade.domain.source.interactor.GetExhSavedSearch
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.interactor.ToggleIncognito
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.ui.browse.feed.FeedViewModel
import eu.kanade.tachiyomi.ui.browse.source.feed.SourceFeedViewModel
import exh.recs.RecommendsArgs
import exh.recs.RecommendsViewModel
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.interactor.CountFeedSavedSearchBySourceId
import tachiyomi.domain.source.interactor.CountFeedSavedSearchGlobal
import tachiyomi.domain.source.interactor.DeleteFeedSavedSearchById
import tachiyomi.domain.source.interactor.DeleteSavedSearchById
import tachiyomi.domain.source.interactor.GetFeedSavedSearchBySourceId
import tachiyomi.domain.source.interactor.GetFeedSavedSearchGlobal
import tachiyomi.domain.source.interactor.GetSavedSearchById
import tachiyomi.domain.source.interactor.GetSavedSearchBySourceId
import tachiyomi.domain.source.interactor.GetSavedSearchBySourceIdFeed
import tachiyomi.domain.source.interactor.GetSavedSearchGlobalFeed
import tachiyomi.domain.source.interactor.InsertFeedSavedSearch
import tachiyomi.domain.source.interactor.ReorderFeed
import tachiyomi.domain.source.interactor.ReorderSavedSearch
import tachiyomi.domain.source.interactor.UpdateSavedSearch
import tachiyomi.domain.source.interactor.UpsertSavedSearch
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.source.service.SourceManager

/**
 * The feed/source-feed/search/recommends card state resolves the Hitomi membership flow through
 * [membershipFlow]: a family favorite is shown, removing it emits the non-favorite exact row, and a
 * null membership falls back to the current listing row instead of retaining the stale favorite.
 */
class HitomiMembershipConsumerFlowTest {

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val listingRow = Manga.create().copy(
        id = 101L,
        source = HitomiIdentity.SOURCE_IDS.first(),
        favorite = false,
        url = "https://hitomi.la/galleries/15001.html",
    )
    private val favoriteRow = Manga.create().copy(
        id = 99L,
        source = HitomiIdentity.SOURCE_IDS[1],
        favorite = true,
        url = listingRow.url,
    )
    private val exactRow = Manga.create().copy(
        id = 102L,
        source = listingRow.source,
        favorite = false,
        url = listingRow.url,
    )

    @Test
    fun `feed and source feed membership flows follow favorite to exact row then listing fallback`() =
        runBlocking<Unit> {
            val membership = MutableStateFlow<Manga?>(favoriteRow)
            val getManga = membershipGetManga(membership)
            val feed = feedViewModel(getManga)
            try {
                assertMembershipTransition(
                    membership = membership,
                    flow = feed.membershipFlow(listingRow),
                )
            } finally {
                feed.viewModelScope.coroutineContext.job.cancelAndJoin() // KNS
            }

            membership.value = favoriteRow
            val sourceFeed = sourceFeedViewModel(getManga)
            try {
                assertMembershipTransition(
                    membership = membership,
                    flow = sourceFeed.membershipFlow(listingRow),
                )
            } finally {
                sourceFeed.viewModelScope.coroutineContext.job.cancelAndJoin() // KNS
            }
        }

    @Test
    fun `recommends membership flow follows favorite to exact row then listing fallback`() =
        runBlocking<Unit> {
            val membership = MutableStateFlow<Manga?>(favoriteRow)
            val viewModel = RecommendsViewModel(
                args = RecommendsArgs.MergedSourceMangas(emptyList()),
                getManga = membershipGetManga(membership),
                networkToLocalManga = mockk<NetworkToLocalManga>(relaxed = true),
            )
            try {
                assertMembershipTransition(
                    membership = membership,
                    flow = viewModel.membershipFlow(listingRow),
                )
            } finally {
                viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() // KNS
            }
        }

    @Test
    fun `global search membership flow follows favorite to exact row then listing fallback`() =
        runBlocking<Unit> {
            val membership = MutableStateFlow<Manga?>(favoriteRow)
            val viewModel = TestSearchViewModel(membershipGetManga(membership))
            try {
                assertMembershipTransition(
                    membership = membership,
                    flow = viewModel.membershipFlow(listingRow),
                )
            } finally {
                viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() // KNS
            }
        }

    private suspend fun assertMembershipTransition(
        membership: MutableStateFlow<Manga?>,
        flow: Flow<Manga>,
    ) = coroutineScope {
        val first = CompletableDeferred<Manga>()
        val second = CompletableDeferred<Manga>()
        val third = CompletableDeferred<Manga>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            flow.collect { value ->
                when {
                    !first.isCompleted -> first.complete(value)
                    !second.isCompleted -> second.complete(value)
                    !third.isCompleted -> third.complete(value)
                }
            }
        }
        try {
            first.await().id shouldBe favoriteRow.id

            membership.value = exactRow
            val unfavorited = withTimeout(5_000) { second.await() }
            unfavorited.id shouldBe exactRow.id
            unfavorited.favorite shouldBe false
            unfavorited.source shouldBe exactRow.source

            membership.value = null
            val fallback = withTimeout(5_000) { third.await() }
            fallback.id shouldBe listingRow.id
            fallback.favorite shouldBe false
        } finally {
            job.cancel()
        }
    }

    private fun membershipGetManga(membership: MutableStateFlow<Manga?>) = mockk<GetManga> {
        every {
            subscribeForMembership(listingRow.url, listingRow.source)
        } returns membership
    }

    private fun feedViewModel(getManga: GetManga): FeedViewModel {
        val store = InMemoryPreferenceStore()
        val getFeedSavedSearchGlobal = mockk<GetFeedSavedSearchGlobal> {
            every { subscribe() } returns emptyFlow()
        }
        return FeedViewModel(
            sourceManager = mockk<SourceManager>(relaxed = true),
            sourcePreferences = SourcePreferences(store),
            getManga = getManga,
            networkToLocalManga = mockk<NetworkToLocalManga>(relaxed = true),
            getFeedSavedSearchGlobal = getFeedSavedSearchGlobal,
            observeSavedSearches = mockk(relaxed = true) { every { resolve(any()) } returns emptyFlow() },
            countFeedSavedSearchGlobal = mockk(relaxed = true),
            getSavedSearchBySourceId = mockk<GetSavedSearchBySourceId>(relaxed = true),
            insertFeedSavedSearch = mockk<InsertFeedSavedSearch>(relaxed = true),
            deleteFeedSavedSearchById = mockk<DeleteFeedSavedSearchById>(relaxed = true),
            reorderFeed = mockk<ReorderFeed>(relaxed = true),
        )
    }

    private fun sourceFeedViewModel(getManga: GetManga): SourceFeedViewModel {
        val store = InMemoryPreferenceStore()
        val source = mockk<Source>(relaxed = true) {
            every { id } returns listingRow.source
            every { getFilterList() } returns FilterList()
        }
        val sourceManager = mockk<SourceManager>(relaxed = true) {
            coEvery { getOrStub(any()) } returns source
        }
        val getFeedSavedSearchBySourceId = mockk<GetFeedSavedSearchBySourceId> {
            every { subscribe(any()) } returns emptyFlow()
        }
        val getExhSavedSearch = mockk<GetExhSavedSearch> {
            coEvery { await(any(), any()) } returns emptyList()
        }
        val getIncognitoState = mockk<GetIncognitoState> {
            every { subscribe(any()) } returns flowOf(false)
        }
        return SourceFeedViewModel(
            sourceId = listingRow.source,
            uiPreferences = UiPreferences(store),
            sourceManager = sourceManager,
            getManga = getManga,
            networkToLocalManga = mockk<NetworkToLocalManga>(relaxed = true),
            getFeedSavedSearchBySourceId = getFeedSavedSearchBySourceId,
            observeSavedSearches = mockk(relaxed = true) { every { resolve(any()) } returns emptyFlow() },
            countFeedSavedSearchBySourceId = mockk<CountFeedSavedSearchBySourceId>(relaxed = true),
            insertFeedSavedSearch = mockk(relaxed = true),
            deleteFeedSavedSearchById = mockk<DeleteFeedSavedSearchById>(relaxed = true),
            getSavedSearchById = mockk<GetSavedSearchById>(relaxed = true),
            updateSavedSearch = mockk<UpdateSavedSearch>(relaxed = true),
            upsertSavedSearch = mockk<UpsertSavedSearch>(relaxed = true),
            deleteSavedSearchById = mockk<DeleteSavedSearchById>(relaxed = true),
            getExhSavedSearch = getExhSavedSearch,
            reorderSavedSearch = mockk<ReorderSavedSearch>(relaxed = true),
            reorderFeed = mockk<ReorderFeed>(relaxed = true),
            getIncognitoState = getIncognitoState,
            toggleIncognito = mockk<ToggleIncognito>(relaxed = true),
            extensionManager = mockk<ExtensionManager>(relaxed = true),
            sourcePreferences = SourcePreferences(store),
        )
    }

    private class TestSearchViewModel(
        getManga: GetManga,
    ) : eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchViewModel(
        sourcePreferences = SourcePreferences(InMemoryPreferenceStore()),
        sourceManager = mockk<SourceManager>(relaxed = true),
        extensionManager = mockk<ExtensionManager>(relaxed = true),
        networkToLocalManga = mockk<NetworkToLocalManga>(relaxed = true),
        getManga = getManga,
        preferences = SourcePreferences(InMemoryPreferenceStore()),
        sourceCategoryRepository = mockk<SourceCategoryRepository> {
            every { getCategoriesAsFlow() } returns emptyFlow()
        },
    )
}
// KUN <--
