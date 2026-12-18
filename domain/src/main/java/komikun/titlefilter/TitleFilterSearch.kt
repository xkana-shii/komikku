package komikun.titlefilter

import tachiyomi.domain.source.interactor.GetRemoteManga

/**
 * One-shot title filtering for a query derived from an entry title: run it once at the origin that
 * knows the title (a screen, route, or search view model) and pass the resulting visible query
 * verbatim to every source. Manual, saved, feed and genre searches pass [titleDerived] as `false`
 * and stay untouched, as do null/blank queries and the browse listing sentinels.
 */
object TitleFilterSearch {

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
