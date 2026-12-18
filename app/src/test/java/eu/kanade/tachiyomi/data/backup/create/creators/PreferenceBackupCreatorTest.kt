// KUN -->
package eu.kanade.tachiyomi.data.backup.create.creators

import eu.kanade.domain.source.service.SourcePreferences
import io.mockk.every
import io.mockk.mockk
import komikun.titlefilter.TitleFilterConfig
import komikun.titlefilter.TitleFilterPattern
import komikun.titlefilter.TitleFilterPatternType
import komikun.titlefilter.TitleFilterPreferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.history.service.HistoryPreferences
import tachiyomi.domain.source.service.SourceManager

class PreferenceBackupCreatorTest {

    private val pinnedKey = SourcePreferences.PINNED_SOURCES_PREF_KEY

    private fun creatorWith(vararg preferences: Pair<String, Any>): PreferenceBackupCreator {
        val store = mockk<PreferenceStore>()
        every { store.getAll() } returns preferences.toMap()
        return PreferenceBackupCreator(mockk<SourceManager>(relaxed = true), store)
    }

    @Test
    fun `device-local sync settings are not uploaded with app preferences`() {
        val deviceLocalKey = Preference.appStateKey("sync_pinned_sources")
        val creator = creatorWith(deviceLocalKey to true, "sync_library_entries" to true)

        val keys = creator.createApp(includePrivatePreferences = true).map { it.key }

        assertEquals(listOf("sync_library_entries"), keys)
        assertFalse(deviceLocalKey in keys)
    }

    @Test
    fun `manual backups still include the pinned sources`() {
        // Manual/file backups go through createApp unchanged; only the sync upload filters the key.
        val creator = creatorWith(pinnedKey to setOf("1"), "sync_library_entries" to true)

        val keys = creator.createApp(includePrivatePreferences = true).map { it.key }

        assertTrue(pinnedKey in keys)
    }

    @Test
    fun `manual backups do not include the history category filter`() {
        // The filter is device-local app state: it is not even in a manual/file backup, so a restore
        // can never bring foreign category ids back. The keys come from the real preferences, so a
        // preference that loses its app-state wrapper makes this test fail.
        val historyPreferences = HistoryPreferences(InMemoryPreferenceStore())
        val includedKey = historyPreferences.filterIncludedCategories.key()
        val excludedKey = historyPreferences.filterExcludedCategories.key()
        val inclusionWinsKey = historyPreferences.filterCategoryInclusionWins.key()
        val creator = creatorWith(
            includedKey to "1,2",
            excludedKey to "3",
            inclusionWinsKey to true,
            "sync_library_entries" to true,
        )

        val keys = creator.createApp(includePrivatePreferences = true).map { it.key }

        assertEquals(listOf("sync_library_entries"), keys)
        assertFalse(includedKey in keys)
        assertFalse(excludedKey in keys)
        assertFalse(inclusionWinsKey in keys)
    }

    /**
     * The real [InMemoryPreferenceStore] exposes its [Preference] wrappers from `getAll()`, while the
     * Android store exposes raw values; unwrap them so the creator sees the same values it does in
     * production.
     */
    private fun creatorWithRealStore(store: PreferenceStore): PreferenceBackupCreator {
        val rawValueStore = object : PreferenceStore by store {
            override fun getAll(): Map<String, *> = store.getAll().mapValues { (_, value) ->
                if (value is Preference<*>) value.get() else value
            }
        }
        return PreferenceBackupCreator(mockk<SourceManager>(relaxed = true), rawValueStore)
    }

    @Test
    fun `title filter global and per-source preferences are included in app backups`() {
        val store = InMemoryPreferenceStore()
        val preferences = TitleFilterPreferences(store)
        preferences.setGlobalConfig(
            TitleFilterConfig(
                stripLeadingBrackets = true,
                stripTrailingBrackets = true,
                patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "[x]")),
            ),
        )
        preferences.setSourceOverrideEnabled(42L, true)
        preferences.setSourceConfig(42L, TitleFilterConfig(stripTrailingBrackets = true))
        val expectedKeys = setOf(
            TitleFilterPreferences.KEY_STRIP_LEADING_BRACKETS,
            TitleFilterPreferences.KEY_STRIP_TRAILING_BRACKETS,
            TitleFilterPreferences.KEY_PATTERNS,
            TitleFilterPreferences.sourceEnabledKey(42L),
            TitleFilterPreferences.sourceConfigKey(42L),
        )
        val creator = creatorWithRealStore(store)

        listOf(false, true).forEach { includePrivate ->
            val keys = creator.createApp(includePrivatePreferences = includePrivate).map { it.key }

            assertEquals(expectedKeys, keys.toSet())
            keys.forEach { key ->
                assertFalse(Preference.isPrivate(key))
                assertFalse(Preference.isAppState(key))
            }
        }
    }
}
// KUN <--
