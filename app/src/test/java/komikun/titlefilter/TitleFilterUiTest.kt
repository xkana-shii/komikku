// SPDX-License-Identifier: Apache-2.0
// KUN -->
package komikun.titlefilter

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

/**
 * The "Copy filtered title" menu entry must only appear (and only copy) when filtering produced a
 * different, non-blank title, resolved through the source's own override.
 */
class TitleFilterUiTest {

    @Test
    fun `only a differing non-blank filtered title is copyable`() {
        TitleFilterUi.copyableFilteredTitle("Title", "Title") shouldBe null
        TitleFilterUi.copyableFilteredTitle("Title", "") shouldBe null
        TitleFilterUi.copyableFilteredTitle("Title", "   ") shouldBe null
        TitleFilterUi.copyableFilteredTitle("Title", "Filtered") shouldBe "Filtered"
        TitleFilterUi.copyableFilteredTitle("[group] Title", "Title") shouldBe "Title"
    }

    @Test
    fun `library search filters only the entry title with the source override`() {
        val preferences = TitleFilterPreferences(InMemoryPreferenceStore())
        preferences.setGlobalConfig(
            TitleFilterConfig(
                stripLeadingBrackets = true,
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

        val title = "Global [X] Title (Local)"
        // The title selection uses source 42's suffix override, not the global leading brackets rule.
        TitleFilterUi.librarySearchQuery(title, title, 42L, preferences) shouldBe "Global [X] Title"
        // A source without the override uses the global rules.
        TitleFilterUi.librarySearchQuery(title, title, 7L, preferences) shouldBe "[X] Title (Local)"
        TitleFilterUi.librarySearchQuery(title, title, null, preferences) shouldBe "[X] Title (Local)"
        // Author, artist, tag and source-name selections are never title-derived, even when they match the filter.
        TitleFilterUi.librarySearchQuery("Global [X] Author (Local)", title, 42L, preferences) shouldBe
            "Global [X] Author (Local)"
        TitleFilterUi.librarySearchQuery("Global Author", title, 42L, preferences) shouldBe "Global Author"
        TitleFilterUi.librarySearchQuery("[tag]", title, 42L, preferences) shouldBe "[tag]"
    }

    @Test
    fun `the copyable title helper routes through the single title-filter helper`() {
        val preferences = TitleFilterPreferences(InMemoryPreferenceStore())
        preferences.setGlobalConfig(TitleFilterConfig(stripLeadingBrackets = true))
        preferences.setSourceConfig(42L, TitleFilterConfig(stripTrailingBrackets = true))
        preferences.setSourceOverrideEnabled(42L, true)

        TitleFilterUi.filteredTitle("[group] Title (2023)", 42L, preferences) shouldBe "[group] Title"
        TitleFilterUi.filteredTitle("[group] Title (2023)", 7L, preferences) shouldBe "Title (2023)"
    }

    @Test
    fun `the copyable title uses the source override and falls back to global`() {
        val preferences = TitleFilterPreferences(InMemoryPreferenceStore())
        preferences.setGlobalConfig(TitleFilterConfig(stripLeadingBrackets = true))
        preferences.setSourceConfig(42L, TitleFilterConfig(stripTrailingBrackets = true))
        preferences.setSourceOverrideEnabled(42L, true)

        val title = "[group] Title (2023)"
        val globalFiltered = preferences.filter(title, 7L)
        val sourceFiltered = preferences.filter(title, 42L)

        globalFiltered shouldBe "Title (2023)"
        sourceFiltered shouldBe "[group] Title"
        TitleFilterUi.copyableFilteredTitle(title, globalFiltered) shouldBe "Title (2023)"
        TitleFilterUi.copyableFilteredTitle(title, sourceFiltered) shouldBe "[group] Title"
        TitleFilterUi.copyableFilteredTitle("Title", preferences.filter("Title", 42L)) shouldBe null
    }
}
// KUN <--
