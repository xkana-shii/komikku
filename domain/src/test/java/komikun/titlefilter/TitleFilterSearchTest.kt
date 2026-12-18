package komikun.titlefilter

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.source.interactor.GetRemoteManga

class TitleFilterSearchTest {

    private fun preferences(): TitleFilterPreferences {
        val preferences = TitleFilterPreferences(InMemoryPreferenceStore())
        preferences.setGlobalConfig(
            TitleFilterConfig(
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "Global ")),
            ),
        )
        preferences.setSourceConfig(
            42L,
            TitleFilterConfig(
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.SUFFIX, " (Local)")),
            ),
        )
        preferences.setSourceOverrideEnabled(42L, true)
        return preferences
    }

    @Test
    fun `title derived query uses the target source override and falls back to global`() {
        val preferences = preferences()

        assertEquals(
            "Global Title",
            TitleFilterSearch.filterSourceQuery("Global Title (Local)", 42L, true, preferences),
        )
        assertEquals(
            "Title (Local)",
            TitleFilterSearch.filterSourceQuery("Global Title (Local)", 7L, true, preferences),
        )
        assertEquals(
            "Title (Local)",
            TitleFilterSearch.filterSourceQuery("Global Title (Local)", null, true, preferences),
        )
    }

    @Test
    fun `same query sync preserves title derived while an edit clears it`() {
        assertEquals(
            true,
            TitleFilterSearch.titleDerivedAfterQueryEdit("Title", "Title", true),
        )
        assertEquals(
            false,
            TitleFilterSearch.titleDerivedAfterQueryEdit("Title", "Manual", true),
        )
        assertEquals(
            false,
            TitleFilterSearch.titleDerivedAfterQueryEdit("Title", "Title", false),
        )
        assertEquals(
            false,
            TitleFilterSearch.titleDerivedAfterQueryEdit(null, "Manual", true),
        )
        assertEquals(
            true,
            TitleFilterSearch.titleDerivedAfterQueryEdit(null, null, true),
        )
    }

    @Test
    fun `manual queries are never filtered`() {
        val preferences = preferences()

        assertEquals(
            "Global Title (Local)",
            TitleFilterSearch.filterSourceQuery("Global Title (Local)", 42L, false, preferences),
        )
    }

    @Test
    fun `browse listing sentinels and blank queries are left untouched`() {
        val preferences = TitleFilterPreferences(InMemoryPreferenceStore())
        preferences.setGlobalConfig(
            TitleFilterConfig(
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "eu.kanade.")),
            ),
        )

        // A prefix that would corrupt the sentinel if the sentinel guard were missing.
        assertEquals(
            GetRemoteManga.QUERY_POPULAR,
            TitleFilterSearch.filterSourceQuery(GetRemoteManga.QUERY_POPULAR, 42L, true, preferences),
        )
        assertEquals(
            GetRemoteManga.QUERY_LATEST,
            TitleFilterSearch.filterSourceQuery(GetRemoteManga.QUERY_LATEST, 42L, true, preferences),
        )
        assertEquals("", TitleFilterSearch.filterSourceQuery("", 42L, true, preferences))
        assertEquals("   ", TitleFilterSearch.filterSourceQuery("   ", 42L, true, preferences))
        assertNull(TitleFilterSearch.filterSourceQuery(null, 42L, true, preferences))
    }
}
