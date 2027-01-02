package mihon.feature.migration.list.search

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.manga.model.Manga

class SmartSourceSearchEngine(
    extraSearchParams: String?,
    // KUN -->
    private val titleFilter: (sourceId: Long, title: String) -> String = { _, title -> title },
    // KUN <--
) : BaseSmartSearchEngine<SManga>(extraSearchParams) {

    override fun getKey(result: SManga) = result.url

    override fun getTitles(result: SManga) = listOf(result.originalTitle) + result.altTitles

    suspend fun search(source: Source, manga: Manga, deepSearchMode: Boolean): Manga? {
        val searchAction = makeSearchAction(source)
        // KUN -->
        val titles = (listOf(manga.title) + manga.altTitles)
            .map { titleFilter(source.id, it) }
            .distinct()
        // KUN <--
        val result = if (deepSearchMode) {
            deepSearch(searchAction, titles)
        } else {
            regularSearch(searchAction, titles)
        }
        return result?.toDomainManga(source.id)
    }

    // KUN -->
    suspend fun regularSearch(source: Source, title: String): Manga? {
        val filteredTitle = titleFilter(source.id, title)
        return regularSearch(makeSearchAction(source), listOf(filteredTitle))?.toDomainManga(source.id)
    }

    suspend fun deepSearch(source: Source, title: String): Manga? {
        val filteredTitle = titleFilter(source.id, title)
        return deepSearch(makeSearchAction(source), listOf(filteredTitle))?.toDomainManga(source.id)
    }
    // KUN <--

    // Sources aren't main-safe: their default implementations block on the network
    private fun makeSearchAction(source: Source): SearchAction<SManga> = { query ->
        withContext(Dispatchers.IO) { source.getSearchManga(1, query, source.getFilterList()).mangas }
    }
}
