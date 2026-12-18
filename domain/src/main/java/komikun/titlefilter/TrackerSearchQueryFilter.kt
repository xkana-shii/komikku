package komikun.titlefilter

/**
 * Applies the title filter to tracker search queries while leaving tracker-specific prefix queries
 * (`id:` and `my:`) untouched.
 */
object TrackerSearchQueryFilter {

    private val TRACKER_PREFIXES = listOf("id:", "my:")

    fun isTrackerPrefixQuery(query: String): Boolean {
        val trimmed = query.trim()
        return TRACKER_PREFIXES.any { trimmed.startsWith(it, ignoreCase = true) }
    }

    fun filter(query: String, preferences: TitleFilterPreferences, sourceId: Long?): String {
        if (isTrackerPrefixQuery(query)) return query
        return TitleFilterSearch.filterSourceQuery(
            query = query,
            sourceId = sourceId,
            titleDerived = true,
            preferences = preferences,
        ) ?: query
    }

    fun filter(query: String, config: TitleFilterConfig): String {
        if (isTrackerPrefixQuery(query)) return query
        return TitleFilterEngine.filter(query, config)
    }
}
