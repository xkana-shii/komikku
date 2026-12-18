package komikun.titlefilter

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

class TrackerSearchQueryFilterTest {

    private fun preferences(global: TitleFilterConfig? = null, sourceId: Long? = null, source: TitleFilterConfig? = null): TitleFilterPreferences {
        val preferences = TitleFilterPreferences(InMemoryPreferenceStore())
        if (global != null) preferences.setGlobalConfig(global)
        if (sourceId != null && source != null) {
            preferences.setSourceConfig(sourceId, source)
            preferences.setSourceOverrideEnabled(sourceId, true)
        }
        return preferences
    }

    @Test
    fun `title queries use the global filter when no source is given`() {
        val preferences = preferences(
            global = TitleFilterConfig(stripLeadingBrackets = true),
        )

        assertEquals(
            "Title",
            TrackerSearchQueryFilter.filter("[group] Title", preferences, sourceId = null),
        )
    }

    @Test
    fun `title queries use the source override when it is enabled`() {
        val preferences = preferences(
            global = TitleFilterConfig(),
            sourceId = 42L,
            source = TitleFilterConfig(stripLeadingBrackets = true),
        )

        assertEquals(
            "Title",
            TrackerSearchQueryFilter.filter("[group] Title", preferences, sourceId = 42L),
        )
        // The same title is left alone for a source without the override.
        assertEquals(
            "[group] Title",
            TrackerSearchQueryFilter.filter("[group] Title", preferences, sourceId = 7L),
        )
    }

    @Test
    fun `id and my prefix queries are preserved untouched`() {
        val preferences = preferences(
            global = TitleFilterConfig(patterns = listOf(TitleFilterPattern(TitleFilterPatternType.REGEX, ".*"))),
        )

        assertEquals("id:123", TrackerSearchQueryFilter.filter("id:123", preferences, sourceId = 1L))
        assertEquals("my:reading", TrackerSearchQueryFilter.filter("my:reading", preferences, sourceId = 1L))
        assertEquals("ID:123", TrackerSearchQueryFilter.filter("ID:123", preferences, sourceId = 1L))
        assertEquals("  my: list  ", TrackerSearchQueryFilter.filter("  my: list  ", preferences, sourceId = 1L))
    }

    @Test
    fun `prefix detection accepts surrounding whitespace and case variants`() {
        assertTrue(TrackerSearchQueryFilter.isTrackerPrefixQuery("id:1"))
        assertTrue(TrackerSearchQueryFilter.isTrackerPrefixQuery("  MY:list"))
        assertFalse(TrackerSearchQueryFilter.isTrackerPrefixQuery("Title id:1"))
        assertFalse(TrackerSearchQueryFilter.isTrackerPrefixQuery("identity"))
    }

    @Test
    fun `invalid regex in the filter never crashes tracker search`() {
        val preferences = preferences(
            global = TitleFilterConfig(
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.REGEX, "[")),
            ),
        )

        assertEquals(
            "Title",
            TrackerSearchQueryFilter.filter("Title", preferences, sourceId = 3L),
        )
    }
}
