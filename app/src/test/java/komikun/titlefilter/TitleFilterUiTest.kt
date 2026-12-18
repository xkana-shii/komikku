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
