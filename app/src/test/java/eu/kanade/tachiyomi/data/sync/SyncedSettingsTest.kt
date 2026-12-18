package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import komikun.titlefilter.TitleFilterPreferences
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1732), pinned to the fork's settings (the fork has
 * one saved-searches-and-feeds switch, and filters its own device-local preferences before this
 * runs). What these catch: a full copy of this device's settings uploaded over another device's
 * (the ping-pong the change exists to stop), an unchanged setting uploaded anyway, a record kept
 * across a change of section switches (so a section turned on later is uploaded instead of adopted),
 * and a source with no name uploaded as a setting.
 */
class SyncedSettingsTest {

    private fun source(id: Long, name: String) = BackupSource(name = name, sourceId = id)

    private fun pref(key: String, value: String) = BackupPreference(key, StringPreferenceValue(value))

    private fun items(
        sources: List<BackupSource> = emptyList(),
        preferences: List<BackupPreference> = emptyList(),
        extensionStores: List<BackupExtensionStore> = emptyList(),
    ) = SettingsItems(sources = sources, preferences = preferences, extensionStores = extensionStores)

    @Test
    fun `without a record nothing is uploaded`() {
        val upload = settingsUpload(items(preferences = listOf(pref("theme", "dark"))), record = null, ProtoBuf)

        assertTrue(upload.items.sources.isEmpty())
        assertTrue(upload.items.preferences.isEmpty())
        assertTrue(upload.items.extensionStores.isEmpty())
        assertTrue(upload.sent.isEmpty())
    }

    @Test
    fun `only the settings that differ from the record are uploaded`() {
        val local = items(preferences = listOf(pref("theme", "dark"), pref("lang", "en")))
        val record = local.fingerprints(ProtoBuf).filterKeys { it == appPreferenceItemId("lang") }

        val upload = settingsUpload(local, record, ProtoBuf)

        assertEquals(listOf("theme"), upload.items.preferences.map { it.key })
        assertEquals(setOf(appPreferenceItemId("theme")), upload.sent.keys)
    }

    @Test
    fun `an unchanged setting is not uploaded`() {
        val local = items(preferences = listOf(pref("theme", "dark")))

        val upload = settingsUpload(local, local.fingerprints(ProtoBuf), ProtoBuf)

        assertTrue(upload.items.preferences.isEmpty())
        assertTrue(upload.sent.isEmpty())
    }

    @Test
    fun `a reordered saved search is uploaded as a changed setting`() {
        val before = SettingsItems(
            savedSearches = listOf(BackupSavedSearch(name = "Search", query = "q", source = 7, order = 1)),
        )
        val reordered = SettingsItems(
            savedSearches = listOf(BackupSavedSearch(name = "Search", query = "q", source = 7, order = 2)),
        )

        val upload = settingsUpload(reordered, record = before.fingerprints(ProtoBuf), ProtoBuf)

        assertEquals(reordered.savedSearches, upload.items.savedSearches)
        assertEquals(reordered.fingerprints(ProtoBuf), upload.sent)
    }

    @Test
    fun `a string set is fingerprinted independently of its iteration order`() {
        val first = items(preferences = listOf(BackupPreference("cats", StringSetPreferenceValue(setOf("a", "b")))))
        val second = items(preferences = listOf(BackupPreference("cats", StringSetPreferenceValue(setOf("b", "a")))))

        assertEquals(first.fingerprints(ProtoBuf), second.fingerprints(ProtoBuf))
    }

    @Test
    fun `a source without a name is not uploaded for the merge`() {
        val local = items(sources = listOf(source(1, "MangaDex"), source(2, ""), source(3, "  ")))

        assertEquals(listOf(1L), local.forServerMerge().sources.map { it.sourceId })
    }

    @Test
    fun `a device-specific preference is not a setting to upload`() {
        val local = items(preferences = listOf(pref("ext_updates_count", "3"), pref("theme", "dark")))

        assertEquals(listOf("theme"), local.forServerMerge().preferences.map { it.key })
    }

    @Test
    fun `a record made under other section switches counts as none`() {
        val record = SettingsRecord(setOf("appSettings"), mapOf(appPreferenceItemId("theme") to "x"))

        assertEquals(null, record.fingerprintsFor(setOf("appSettings", "sourceSettings")))
        assertEquals(mapOf(appPreferenceItemId("theme") to "x"), record.fingerprintsFor(setOf("appSettings")))
    }

    @Test
    fun `the coverage follows the section switches`() {
        assertEquals(
            setOf("appSettings", "sourceSettings", "privateSettings", "extensionStores"),
            SyncSettings(privateSettings = true, savedSearchesFeeds = false).settingsCoverage(),
        )
    }

    @Test
    fun `a settled record keeps what was sent and what the answer held`() {
        val id = appPreferenceItemId("theme")
        val record = settledSettings(
            stored = null,
            covers = setOf("appSettings"),
            sent = mapOf(id to "sent"),
            answered = mapOf(id to "sent"),
            before = mapOf(id to "sent"),
            after = mapOf(id to "sent"),
            answerIsFull = false,
        )

        assertEquals(mapOf(id to "sent"), record.fingerprints)
        assertEquals(setOf("appSettings"), record.covers)
    }

    @Test
    fun `an answered value the device changed back is recorded as it holds it now`() {
        val id = appPreferenceItemId("theme")
        val record = settledSettings(
            stored = null,
            covers = setOf("appSettings"),
            sent = emptyMap(),
            answered = mapOf(id to "server"),
            before = mapOf(id to "mine"),
            after = mapOf(id to "mine"),
            answerIsFull = false,
        )

        assertEquals(mapOf(id to "mine"), record.fingerprints)
    }

    @Test
    fun `a full answer drops the records of settings the server no longer lists`() {
        val kept = appPreferenceItemId("theme")
        val gone = appPreferenceItemId("old")
        val record = settledSettings(
            stored = SettingsRecord(setOf("appSettings"), mapOf(kept to "a", gone to "b")),
            covers = setOf("appSettings"),
            sent = emptyMap(),
            answered = mapOf(kept to "a"),
            before = mapOf(kept to "a"),
            after = mapOf(kept to "a"),
            answerIsFull = true,
        )

        assertEquals(mapOf(kept to "a"), record.fingerprints)
    }

    @Test
    fun `a partial answer keeps the records it does not mention`() {
        val kept = appPreferenceItemId("theme")
        val untouched = appPreferenceItemId("lang")
        val record = settledSettings(
            stored = SettingsRecord(setOf("appSettings"), mapOf(untouched to "b")),
            covers = setOf("appSettings"),
            sent = mapOf(kept to "a"),
            answered = mapOf(kept to "a"),
            before = mapOf(kept to "a"),
            after = mapOf(kept to "a"),
            answerIsFull = false,
        )

        assertEquals(mapOf(kept to "a", untouched to "b"), record.fingerprints)
    }

    @Test
    fun `records survive being stored as preference entries`() {
        val entries = mapOf(
            appPreferenceItemId("theme") to "Zm9v",
            ItemId("source", "12") to "YmFy",
        ).encodeSettingEntries()

        assertEquals(mapOf(appPreferenceItemId("theme") to "Zm9v", ItemId("source", "12") to "YmFy"), decodeSyncedSettings(entries))
    }

    @Test
    fun `an entry that cannot be read is skipped`() {
        // fewer than three parts cannot name an item; an entry with three parts is read as one
        val entries = setOf("garbage", "a;b") + mapOf(appPreferenceItemId("theme") to "x").encodeSettingEntries()

        assertEquals(mapOf(appPreferenceItemId("theme") to "x"), decodeSyncedSettings(entries))
    }

    // KUN -->
    @Test
    fun `title filter preferences are not treated as device specific settings`() {
        val preferences = listOf(
            BackupPreference(TitleFilterPreferences.KEY_STRIP_LEADING_BRACKETS, BooleanPreferenceValue(true)),
            BackupPreference(TitleFilterPreferences.KEY_STRIP_TRAILING_BRACKETS, BooleanPreferenceValue(true)),
            BackupPreference(TitleFilterPreferences.KEY_PATTERNS, StringPreferenceValue("[]")),
            BackupPreference(TitleFilterPreferences.sourceEnabledKey(42L), BooleanPreferenceValue(true)),
            BackupPreference(TitleFilterPreferences.sourceConfigKey(42L), StringPreferenceValue("{}")),
        )
        val local = items(preferences = preferences)
        val keys = preferences.map { it.key }

        assertEquals(keys, local.forServerMerge().preferences.map { it.key })
        assertEquals(keys, local.withoutDeviceSpecific().preferences.map { it.key })
    }

    @Test
    fun `per-source title filter changes upload only when source settings are on`() {
        val globalBefore = pref(TitleFilterPreferences.KEY_PATTERNS, "[]")
        val sourceBefore = pref(TitleFilterPreferences.sourceConfigKey(42L), "{}")
        val beforeItems = items(preferences = listOf(globalBefore, sourceBefore))
        val beforeFingerprints = beforeItems.fingerprints(ProtoBuf)
        val record = mapOf(
            appPreferenceItemId(globalBefore.key) to beforeFingerprints.getValue(appPreferenceItemId(globalBefore.key)),
            appPreferenceItemId(sourceBefore.key) to beforeFingerprints.getValue(appPreferenceItemId(sourceBefore.key)),
        )
        val changed = items(
            preferences = listOf(
                pref(TitleFilterPreferences.KEY_PATTERNS, "[\"new\"]"),
                pref(TitleFilterPreferences.sourceConfigKey(42L), "{\"changed\":true}"),
            ),
        )

        val sourceOff = settingsUpload(
            changed.withEnabledSectionPreferences(appSettings = true, sourceSettings = false),
            record,
            ProtoBuf,
        )
        assertEquals(listOf(TitleFilterPreferences.KEY_PATTERNS), sourceOff.items.preferences.map { it.key })

        val sourceOn = settingsUpload(
            changed.withEnabledSectionPreferences(appSettings = true, sourceSettings = true),
            record,
            ProtoBuf,
        )
        assertEquals(
            listOf(TitleFilterPreferences.KEY_PATTERNS, TitleFilterPreferences.sourceConfigKey(42L)),
            sourceOn.items.preferences.map { it.key },
        )
    }

    @Test
    fun `disabled section preferences are excluded before section-aware filtering`() {
        val preferences = listOf(
            BackupPreference(TitleFilterPreferences.KEY_PATTERNS, StringPreferenceValue("[]")),
            BackupPreference(TitleFilterPreferences.sourceConfigKey(42L), StringPreferenceValue("{}")),
            BackupPreference("theme", StringPreferenceValue("dark")),
        )
        val local = items(preferences = preferences)

        assertEquals(
            listOf(TitleFilterPreferences.sourceConfigKey(42L)),
            local.withEnabledSectionPreferences(appSettings = false, sourceSettings = true).preferences.map { it.key },
        )
        assertEquals(
            listOf(TitleFilterPreferences.KEY_PATTERNS, "theme"),
            local.withEnabledSectionPreferences(appSettings = true, sourceSettings = false).preferences.map { it.key },
        )
        assertTrue(
            local.withEnabledSectionPreferences(appSettings = false, sourceSettings = false).preferences.isEmpty(),
        )
    }

    @Test
    fun `disabled section preference keys are not settled from a full answer`() {
        val global = pref(TitleFilterPreferences.KEY_PATTERNS, "[]")
        val source = pref(TitleFilterPreferences.sourceConfigKey(42L), "{}")
        val answeredItems = items(preferences = listOf(global, source))
            .withEnabledSectionPreferences(appSettings = true, sourceSettings = false)
        val answered = answeredItems.fingerprints(ProtoBuf)
        val record = settledSettings(
            stored = SettingsRecord(
                setOf("appSettings"),
                mapOf(appPreferenceItemId(source.key) to "stale"),
            ),
            covers = setOf("appSettings"),
            sent = emptyMap(),
            answered = answered,
            before = answered,
            after = answered,
            answerIsFull = true,
        )

        assertEquals(setOf(appPreferenceItemId(global.key)), record.fingerprints.keys)
    }
    // KUN <--
}
