package komikun.titlefilter

import tachiyomi.domain.source.interactor.GetRemoteManga

/**
 * Applies the title filter to a source search query, but only when the query came from an entry
 * title. Manual, saved, feed and genre searches pass [titleDerived] as `false` and stay untouched,
 * as do null/blank queries and the browse listing sentinels.
 */
object TitleFilterSearch {

    /**
     * Keeps [currentTitleDerived] when the query text did not change, so a programmatic sync of the
     * same text (e.g. a toolbar echoing the entry title) does not clear the origin flag. A real edit
     * makes the new query manual.
     */
    fun titleDerivedAfterQueryEdit(
        currentQuery: String?,
        newQuery: String?,
        currentTitleDerived: Boolean,
    ): Boolean = if (newQuery == currentQuery) currentTitleDerived else false

    fun filterSourceQuery(
        query: String?,
        sourceId: Long?,
        titleDerived: Boolean,
        preferences: TitleFilterPreferences,
    ): String? {
        if (!titleDerived) return query
        if (query.isNullOrBlank()) return query
        if (query == GetRemoteManga.QUERY_POPULAR || query == GetRemoteManga.QUERY_LATEST) return query
        return preferences.filter(query, sourceId)
    }
}
