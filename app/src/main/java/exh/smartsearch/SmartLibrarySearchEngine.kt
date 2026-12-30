package exh.smartsearch

import mihon.feature.migration.list.search.BaseSmartSearchEngine
import tachiyomi.domain.library.model.LibraryManga

class SmartLibrarySearchEngine(
    extraSearchParams: String? = null,
) : BaseSmartSearchEngine<LibraryManga>(extraSearchParams, 0.7) {

    override fun getKey(result: LibraryManga) = result.manga.url

    override fun getTitles(result: LibraryManga) = listOf(result.manga.ogTitle) + result.manga.altTitles

    suspend fun smartSearch(library: List<LibraryManga>, title: String): LibraryManga? =
        deepSearch(
            { query ->
                library.filter { item ->
                    item.manga.ogTitle.contains(query, true) ||
                        // KNS -->
                        item.manga.altTitles.any { it.contains(query, true) }
                    // KNS <--
                }
            },
            listOf(title),
        )
}
