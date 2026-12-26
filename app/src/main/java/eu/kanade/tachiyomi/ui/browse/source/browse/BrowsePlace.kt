package eu.kanade.tachiyomi.ui.browse.source.browse

import androidx.paging.PagingSource
import androidx.paging.PagingState
import exh.metadata.metadata.RaisedSearchMetadata
import kotlinx.serialization.Serializable
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.repository.SourcePagingSource

// KNS -->
/** Where a source was left: what was listed, with which filters, and the entries that had been loaded. */
@Serializable
data class BrowsePlace(
    /** The listing's own query, `null` for a search by filters only. */
    val listingQuery: String? = null,
    val savedSearchId: Long? = null,
    val toolbarQuery: String? = null,
    /** The filters of the listing as JSON. */
    val listingFilters: String? = null,
    /** The filters picked in the sheet, which may not be applied yet, when they differ from [listingFilters]. */
    val sheetFilters: String? = null,
    val pages: LoadedPages? = null,
)

/** The entries loaded so far, by database id, and the key of the page after them. */
@Serializable
data class LoadedPages(
    val mangaIds: List<Long>,
    val nextKey: Long? = null,
)

/**
 * Records what [delegate] loads, and can start from the entries of an earlier run instead of the first page: they show
 * right away and in the same order, and only the pages after them come from the source.
 */
internal class ResumablePagingSource(
    private val delegate: SourcePagingSource,
    private val resumeFrom: LoadedPages?,
    private val getManga: suspend (Long) -> Manga?,
    private val onLoaded: (LoadedPages) -> Unit,
) : PagingSource<Long, Pair<Manga, RaisedSearchMetadata?>>() {

    private var resumed = false
    private val resumedUrls = HashSet<String>()
    private val loadedIds = ArrayList<Long>()

    init {
        delegate.registerInvalidatedCallback(::invalidate)
        registerInvalidatedCallback(delegate::invalidate)
    }

    override suspend fun load(params: LoadParams<Long>): LoadResult<Long, Pair<Manga, RaisedSearchMetadata?>> {
        if (resumeFrom != null && params is LoadParams.Refresh) {
            val mangas = resumeFrom.mangaIds.mapNotNull { getManga(it) }
            if (mangas.isNotEmpty()) {
                resumed = true
                mangas.mapTo(resumedUrls) { it.url }
                return LoadResult.Page<Long, Pair<Manga, RaisedSearchMetadata?>>(
                    data = mangas.map { it to null },
                    prevKey = null,
                    nextKey = resumeFrom.nextKey,
                ).also(::record)
            }
        }
        val result = delegate.load(params)
        if (result !is LoadResult.Page) return result
        // New content pushes entries that are already shown onto the next pages
        val page = if (resumed) {
            result.copy(data = result.data.filterNot { (manga, _) -> manga.url in resumedUrls })
        } else {
            result
        }
        return page.also(::record)
    }

    private fun record(page: LoadResult.Page<Long, Pair<Manga, RaisedSearchMetadata?>>) {
        page.data.mapTo(loadedIds) { (manga, _) -> manga.id }
        onLoaded(LoadedPages(loadedIds.toList(), page.nextKey))
    }

    // Refreshing resumed entries starts over, as their single page doesn't tell which one of the source it was
    override fun getRefreshKey(state: PagingState<Long, Pair<Manga, RaisedSearchMetadata?>>): Long? =
        if (resumed) null else delegate.getRefreshKey(state)
}
// KNS <--
