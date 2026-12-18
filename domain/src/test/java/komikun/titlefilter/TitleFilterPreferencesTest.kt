package komikun.titlefilter

import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference

class TitleFilterPreferencesTest {

    private val globalConfig = TitleFilterConfig(
        stripLeadingBrackets = true,
        stripTrailingBrackets = false,
        patterns = listOf(
            TitleFilterPattern(TitleFilterPatternType.PREFIX, "prefix"),
            TitleFilterPattern(TitleFilterPatternType.REGEX, "\\s+\\(\\d{4}\\)$"),
        ),
    )

    private val sourceConfig = TitleFilterConfig(
        stripLeadingBrackets = false,
        stripTrailingBrackets = true,
        patterns = listOf(TitleFilterPattern(TitleFilterPatternType.SUFFIX, "suffix")),
    )

    @Test
    fun `global config round trips through the store`() {
        val store = InMemoryPreferenceStore()
        TitleFilterPreferences(store).setGlobalConfig(globalConfig)

        val restored = TitleFilterPreferences(store)

        assertEquals(globalConfig, restored.globalConfig())
        assertTrue(restored.stripLeadingBrackets.get())
        assertFalse(restored.stripTrailingBrackets.get())
    }

    @Test
    fun `source override uses the source config exclusively when enabled`() {
        val store = InMemoryPreferenceStore()
        val preferences = TitleFilterPreferences(store)
        preferences.setGlobalConfig(globalConfig)
        preferences.setSourceConfig(42L, sourceConfig)
        preferences.setSourceOverrideEnabled(42L, true)

        assertEquals(sourceConfig, preferences.resolve(42L))
        assertEquals(
            "[tag] Title",
            preferences.filter("[tag] Title suffix", 42L),
        )
        // Global remains untouched by the source override.
        assertEquals(globalConfig, preferences.globalConfig())
    }

    @Test
    fun `disabled source override falls back to the global config`() {
        val store = InMemoryPreferenceStore()
        val preferences = TitleFilterPreferences(store)
        preferences.setGlobalConfig(globalConfig)
        preferences.setSourceConfig(42L, sourceConfig)
        preferences.setSourceOverrideEnabled(42L, false)

        assertEquals(globalConfig, preferences.resolve(42L))
        assertEquals(globalConfig, preferences.resolve(null))
        assertEquals("Title", preferences.filter("[global] prefix Title (2023)", 42L))
    }

    @Test
    fun `malformed json is tolerated`() {
        val store = InMemoryPreferenceStore()
        store.getString(TitleFilterPreferences.KEY_PATTERNS, "[]").set("{not json")
        store.getString(TitleFilterPreferences.sourceConfigKey(7L), "").set("[{broken")
        store.getBoolean(TitleFilterPreferences.sourceEnabledKey(7L), false).set(true)

        val preferences = TitleFilterPreferences(store)

        assertEquals(TitleFilterConfig(), preferences.globalConfig())
        assertEquals(TitleFilterConfig(), preferences.sourceConfig(7L))
    }

    @Test
    fun `stored keys are plain preferences`() {
        val store = InMemoryPreferenceStore()
        val preferences = TitleFilterPreferences(store)
        preferences.setGlobalConfig(globalConfig)
        preferences.setSourceConfig(42L, sourceConfig)
        preferences.setSourceOverrideEnabled(42L, true)

        val keys = store.getAll().keys
        assertEquals(
            setOf(
                "pref_title_filter_strip_leading_brackets",
                "pref_title_filter_strip_trailing_brackets",
                "pref_title_filter_patterns",
                "pref_title_filter_source_42",
                "pref_title_filter_source_42_enabled",
            ),
            keys,
        )
        keys.forEach { key ->
            assertTrue(TitleFilterPreferences.isTitleFilterPreferenceKey(key))
            assertFalse(Preference.isPrivate(key))
            assertFalse(Preference.isAppState(key))
        }
        assertFalse(TitleFilterPreferences.isTitleFilterPreferenceKey("other_pref"))
    }

    @Test
    fun `source config is independent of the global config and other sources`() {
        val store = InMemoryPreferenceStore()
        val preferences = TitleFilterPreferences(store)
        preferences.setGlobalConfig(globalConfig)
        preferences.setSourceConfig(1L, sourceConfig)

        assertEquals(sourceConfig, preferences.sourceConfig(1L))
        assertEquals(TitleFilterConfig(), preferences.sourceConfig(2L))

        preferences.setSourceConfig(2L, sourceConfig.copy(stripLeadingBrackets = true))
        assertEquals(sourceConfig, preferences.sourceConfig(1L))
        assertEquals(globalConfig, preferences.globalConfig())

        preferences.setGlobalConfig(globalConfig.copy(stripLeadingBrackets = false))
        assertEquals(sourceConfig, preferences.sourceConfig(1L))
    }

    @Test
    fun `source override enabled preference reflects writes`() {
        val preferences = TitleFilterPreferences(InMemoryPreferenceStore())

        assertFalse(preferences.isSourceOverrideEnabled(9L))
        preferences.sourceOverrideEnabledPreference(9L).set(true)

        assertTrue(preferences.isSourceOverrideEnabled(9L))
        assertTrue(preferences.sourceOverrideEnabledPreference(9L).get())
    }

    @Test
    fun `source override enabled changes emit initial and updated values`() = runTest {
        val preferences = TitleFilterPreferences(InMemoryPreferenceStore())
        val emissions = mutableListOf<Boolean>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            preferences.sourceOverrideEnabledChanges(9L).collect { emissions.add(it) }
        }
        advanceUntilIdle()
        assertEquals(listOf(false), emissions)

        preferences.setSourceOverrideEnabled(9L, true)
        advanceUntilIdle()
        assertEquals(listOf(false, true), emissions)

        preferences.setSourceOverrideEnabled(9L, false)
        advanceUntilIdle()
        assertEquals(listOf(false, true, false), emissions)
        job.cancel()
    }

    @Test
    fun `source config changes emit initial and updated configs`() = runTest {
        val preferences = TitleFilterPreferences(InMemoryPreferenceStore())
        val emissions = mutableListOf<TitleFilterConfig>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            preferences.sourceConfigChanges(42L).collect { emissions.add(it) }
        }
        advanceUntilIdle()
        assertEquals(listOf(TitleFilterConfig()), emissions)

        preferences.setSourceConfig(42L, sourceConfig)
        advanceUntilIdle()
        assertEquals(listOf(TitleFilterConfig(), sourceConfig), emissions)

        // A later write from the patterns screen must refresh the same collector.
        val updated = sourceConfig.copy(
            patterns = sourceConfig.patterns + TitleFilterPattern(TitleFilterPatternType.REGEX, "\\d+"),
        )
        preferences.setSourceConfig(42L, updated)
        advanceUntilIdle()
        assertEquals(listOf(TitleFilterConfig(), sourceConfig, updated), emissions)
        job.cancel()
    }

    @Test
    fun `per source preference key classification accepts only numeric source id keys`() {
        assertTrue(TitleFilterPreferences.isPerSourcePreferenceKey("pref_title_filter_source_0"))
        assertTrue(TitleFilterPreferences.isPerSourcePreferenceKey("pref_title_filter_source_0_enabled"))
        assertTrue(TitleFilterPreferences.isPerSourcePreferenceKey("pref_title_filter_source_42"))
        assertTrue(TitleFilterPreferences.isPerSourcePreferenceKey("pref_title_filter_source_42_enabled"))
        assertTrue(TitleFilterPreferences.isPerSourcePreferenceKey(TitleFilterPreferences.sourceConfigKey(Long.MAX_VALUE)))
        assertTrue(TitleFilterPreferences.isPerSourcePreferenceKey(TitleFilterPreferences.sourceEnabledKey(Long.MAX_VALUE)))

        val rejected = listOf(
            "pref_title_filter_source_",
            "pref_title_filter_source__enabled",
            "pref_title_filter_source_abc",
            "pref_title_filter_source_42_enabled_extra",
            "pref_title_filter_source_42_enabled_enabled",
            "pref_title_filter_source_-1",
            "pref_title_filter_source_+1",
            "pref_title_filter_source_999999999999999999999999",
            "pref_title_filter_source_overrides",
        )
        rejected.forEach { key ->
            assertFalse(TitleFilterPreferences.isPerSourcePreferenceKey(key), key)
            assertTrue(TitleFilterPreferences.isTitleFilterPreferenceKey(key), key)
        }
        assertFalse(TitleFilterPreferences.isPerSourcePreferenceKey(TitleFilterPreferences.KEY_PATTERNS))
        assertFalse(TitleFilterPreferences.isPerSourcePreferenceKey("other_pref"))
    }

    @Test
    fun `global title filter key classification matches only the three global keys`() {
        val globalKeys = setOf(
            TitleFilterPreferences.KEY_STRIP_LEADING_BRACKETS,
            TitleFilterPreferences.KEY_STRIP_TRAILING_BRACKETS,
            TitleFilterPreferences.KEY_PATTERNS,
        )
        globalKeys.forEach { key ->
            assertTrue(TitleFilterPreferences.isGlobalTitleFilterPreferenceKey(key))
            assertTrue(TitleFilterPreferences.isTitleFilterPreferenceKey(key))
            assertFalse(TitleFilterPreferences.isPerSourcePreferenceKey(key))
        }
        listOf(
            TitleFilterPreferences.sourceConfigKey(1L),
            TitleFilterPreferences.sourceEnabledKey(1L),
            "pref_title_filter_source_overrides",
            "pref_title_filter_other",
            "other_pref",
        ).forEach { key ->
            assertFalse(TitleFilterPreferences.isGlobalTitleFilterPreferenceKey(key), key)
        }
    }

    @Test
    fun `global config changes emit updated config after writes`() = runTest {
        val preferences = TitleFilterPreferences(InMemoryPreferenceStore())
        val emissions = mutableListOf<TitleFilterConfig>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            preferences.globalConfigChanges().collect { emissions.add(it) }
        }
        advanceUntilIdle()
        assertEquals(TitleFilterConfig(), emissions.first())

        preferences.setGlobalConfig(globalConfig)
        advanceUntilIdle()
        assertEquals(globalConfig, emissions.last())

        val updated = globalConfig.copy(
            stripTrailingBrackets = true,
            patterns = listOf(TitleFilterPattern(TitleFilterPatternType.PREFIX, "new")),
        )
        preferences.setGlobalConfig(updated)
        advanceUntilIdle()
        assertEquals(updated, emissions.last())
        assertEquals(emissions.distinct(), emissions)
        job.cancel()
    }
}
