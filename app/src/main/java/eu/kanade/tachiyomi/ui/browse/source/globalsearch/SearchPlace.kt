package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import kotlinx.serialization.Serializable

// KNS -->
/** Where a global search was left: the query, the sources it covered and the results that had arrived. */
@Serializable
data class SearchPlace(
    val query: String,
    /** The text in the search field, when it was edited after searching. */
    val typedQuery: String? = null,
    val categoryId: Long? = null,
    val sources: List<SourceResults> = emptyList(),
) {
    /** [mangaIds] are database ids. Without [loaded] the source is searched again: it was loading or had failed. */
    @Serializable
    data class SourceResults(
        val sourceId: Long,
        val loaded: Boolean = false,
        val mangaIds: List<Long> = emptyList(),
    )
}
// KNS <--
