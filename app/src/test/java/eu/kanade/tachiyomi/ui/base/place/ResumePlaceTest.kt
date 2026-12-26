package eu.kanade.tachiyomi.ui.base.place

import androidx.paging.PagingSource
import androidx.paging.PagingSource.LoadParams
import androidx.paging.PagingSource.LoadResult
import androidx.paging.PagingState
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowsePlace
import eu.kanade.tachiyomi.ui.browse.source.browse.LoadedPages
import eu.kanade.tachiyomi.ui.browse.source.browse.ResumablePagingSource
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchPlace
import exh.metadata.metadata.RaisedSearchMetadata
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga

// KNS -->
class ResumePlaceTest {

    private fun manga(id: Long) = Manga.create().copy(id = id, url = "/$id")

    private class FakeSource(private val pages: Map<Long, List<Manga>>) :
        PagingSource<Long, Pair<Manga, RaisedSearchMetadata?>>() {
        val requested = mutableListOf<Long>()

        override suspend fun load(params: LoadParams<Long>): LoadResult<Long, Pair<Manga, RaisedSearchMetadata?>> {
            val page = params.key ?: 1
            requested += page
            return LoadResult.Page(
                data = pages.getValue(page).map { it to null },
                prevKey = null,
                nextKey = (page + 1).takeIf { it in pages },
            )
        }

        override fun getRefreshKey(state: PagingState<Long, Pair<Manga, RaisedSearchMetadata?>>): Long? = null
    }

    private val source = FakeSource(
        mapOf(
            1L to listOf(manga(1), manga(2)),
            2L to listOf(manga(3), manga(4)),
            // New content pushed 3 and 4 down since page 2 was loaded
            3L to listOf(manga(4), manga(5)),
        ),
    )
    private var loaded: LoadedPages? = null

    private fun resumable(from: LoadedPages?, getManga: suspend (Long) -> Manga? = { manga(it) }) =
        ResumablePagingSource(source, from, getManga) { loaded = it }

    private suspend fun ResumablePagingSource.refresh() = load(LoadParams.Refresh(null, 25, false)).ids()

    private suspend fun ResumablePagingSource.append(key: Long) = load(LoadParams.Append(key, 25, false)).ids()

    private fun LoadResult<Long, Pair<Manga, RaisedSearchMetadata?>>.ids() =
        shouldBeInstanceOf<LoadResult.Page<Long, Pair<Manga, RaisedSearchMetadata?>>>().data.map { it.first.id }

    @Test
    fun `a new listing loads from the source and records every page`() = runTest {
        val paging = resumable(null)
        paging.refresh() shouldBe listOf(1, 2)
        paging.append(2) shouldBe listOf(3, 4)

        loaded shouldBe LoadedPages(listOf(1, 2, 3, 4), nextKey = 3)
    }

    @Test
    fun `a resumed listing shows the loaded entries without asking the source`() = runTest {
        val paging = resumable(LoadedPages(listOf(1, 2, 3, 4), nextKey = 3))

        paging.refresh() shouldBe listOf(1, 2, 3, 4)
        source.requested shouldBe emptyList()
        loaded shouldBe LoadedPages(listOf(1, 2, 3, 4), nextKey = 3)
    }

    @Test
    fun `pages after a resumed listing leave out entries already shown`() = runTest {
        val paging = resumable(LoadedPages(listOf(1, 2, 3, 4), nextKey = 3))
        paging.refresh()

        paging.append(3) shouldBe listOf(5)
        loaded shouldBe LoadedPages(listOf(1, 2, 3, 4, 5), nextKey = null)
    }

    @Test
    fun `a listing whose entries are gone loads from the source again`() = runTest {
        resumable(LoadedPages(listOf(8, 9), nextKey = 3), getManga = { null }).refresh() shouldBe listOf(1, 2)
    }

    @Test
    fun `places survive being saved`() {
        val browse = BrowsePlace("query", 4, "typed", "[]", null, LoadedPages((1L..3000L).toList(), 7))
        val bytes = PlaceCodec.encode(BrowsePlace.serializer(), browse)!!
        PlaceCodec.decode(BrowsePlace.serializer(), bytes) shouldBe browse
        PlaceCodec.decode(BrowsePlace.serializer(), PlaceCodec.encode(BrowsePlace.serializer(), BrowsePlace())!!) shouldBe
            BrowsePlace()

        val search = SearchPlace(
            query = "query",
            sources = listOf(
                SearchPlace.SourceResults(1, loaded = true, mangaIds = listOf(5, 6)),
                SearchPlace.SourceResults(2, loaded = true),
                SearchPlace.SourceResults(3),
            ),
        )
        PlaceCodec.decode(SearchPlace.serializer(), PlaceCodec.encode(SearchPlace.serializer(), search)!!) shouldBe search
    }

    @Test
    fun `a place that can't be read is ignored`() {
        PlaceCodec.decode(BrowsePlace.serializer(), byteArrayOf(1, 2, 3)) shouldBe null
    }
}
// KNS <--
