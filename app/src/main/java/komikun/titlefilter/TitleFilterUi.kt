// SPDX-License-Identifier: Apache-2.0
package komikun.titlefilter

/**
 * Presentation helpers for the title filter. The copy-filtered-title menu entry is only useful
 * when filtering actually produced a different, non-blank title.
 */
object TitleFilterUi {
    fun copyableFilteredTitle(rawTitle: String, filteredTitle: String): String? =
        filteredTitle.takeIf { it.isNotBlank() && it != rawTitle }

    /**
     * The library search query for a manga menu selection: only the entry title is title-derived
     * and filtered once for the entry's source; author, artist, tag and source selections stay raw.
     */
    fun librarySearchQuery(
        selectedQuery: String,
        title: String,
        sourceId: Long?,
        preferences: TitleFilterPreferences,
    ): String {
        if (selectedQuery != title) return selectedQuery
        return TitleFilterSearch.filterSourceQuery(
            query = selectedQuery,
            sourceId = sourceId,
            titleDerived = true,
            preferences = preferences,
        ) ?: selectedQuery
    }

    /** The filtered entry title used by the copy-filtered-title menu entry. */
    fun filteredTitle(
        title: String,
        sourceId: Long?,
        preferences: TitleFilterPreferences,
    ): String = TitleFilterSearch.filterSourceQuery(
        query = title,
        sourceId = sourceId,
        titleDerived = true,
        preferences = preferences,
    ) ?: title
}
