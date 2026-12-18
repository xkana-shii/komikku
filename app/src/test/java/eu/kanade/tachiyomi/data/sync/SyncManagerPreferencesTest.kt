// KUN -->
package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.create.filterAppPreferencesBySections
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import komikun.titlefilter.TitleFilterPreferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SyncManagerPreferencesTest {

    private val pinnedKey = SourcePreferences.PINNED_SOURCES_PREF_KEY

    private fun preferences(vararg keys: String): List<BackupPreference> {
        return keys.map { BackupPreference(it, BooleanPreferenceValue(true)) }
    }

    @Test
    fun `pinned sources are not uploaded when the setting is off`() {
        val filtered = SyncManager.filterSyncableAppPreferences(
            preferences(pinnedKey, "sync_library_entries"),
            syncPinnedSources = false,
        )

        assertEquals(listOf("sync_library_entries"), filtered.map { it.key })
    }

    @Test
    fun `pinned sources are uploaded when the setting is on`() {
        val filtered = SyncManager.filterSyncableAppPreferences(
            preferences(pinnedKey, "sync_library_entries"),
            syncPinnedSources = true,
        )

        assertTrue(pinnedKey in filtered.map { it.key })
        assertEquals(2, filtered.size)
    }

    @Test
    fun `other device-local preferences stay excluded from the sync upload`() {
        val filtered = SyncManager.filterSyncableAppPreferences(
            preferences(
                "sync_service",
                "tablet_ui_mode",
                "connection_webdav_url",
                pinnedKey,
            ),
            syncPinnedSources = true,
        )

        // Only the (enabled) pinned-source key survives the device-local exclusions.
        assertEquals(listOf(pinnedKey), filtered.map { it.key })
    }

    @Test
    fun `non-v2 sync restores union the synced pins instead of replacing them`() {
        val options = SyncManager.syncRestoreOptions(
            SyncSettings(syncPinnedSources = true),
            protocolV2 = false,
        )

        assertFalse(options.skipPinnedSources)
        assertFalse(options.replacePinnedSources)
    }

    @Test
    fun `v2 sync restores replace the local pins`() {
        val options = SyncManager.syncRestoreOptions(
            SyncSettings(syncPinnedSources = true),
            protocolV2 = true,
        )

        assertFalse(options.skipPinnedSources)
        assertTrue(options.replacePinnedSources)
    }

    @Test
    fun `sync with pinned sources off skips the restore`() {
        val options = SyncManager.syncRestoreOptions(
            SyncSettings(syncPinnedSources = false),
            protocolV2 = true,
        )

        assertTrue(options.skipPinnedSources)
        assertFalse(options.replacePinnedSources)
    }

    @Test
    fun `stale remote pinned key does not count as a preference change when pins are device-local`() {
        val remote = preferences(pinnedKey, "sync_library_entries")
        val upload = preferences("sync_library_entries")

        assertFalse(
            SyncManager.hasSyncPreferenceChanges(
                remotePreferences = remote,
                uploadedPreferences = upload,
                syncPinnedSources = false,
            ),
        )
    }

    @Test
    fun `a remote payload with only the stale pinned key counts as no change`() {
        assertFalse(
            SyncManager.hasSyncPreferenceChanges(
                remotePreferences = preferences(pinnedKey),
                uploadedPreferences = emptyList(),
                syncPinnedSources = false,
            ),
        )
    }

    @Test
    fun `real preference changes are still detected when pins are device-local`() {
        val remote = preferences(pinnedKey, "sync_library_entries", "sync_new_flag")
        val upload = preferences("sync_library_entries")

        assertTrue(
            SyncManager.hasSyncPreferenceChanges(
                remotePreferences = remote,
                uploadedPreferences = upload,
                syncPinnedSources = false,
            ),
        )
    }

    @Test
    fun `pinned source changes still count when pins are synced`() {
        assertTrue(
            SyncManager.hasSyncPreferenceChanges(
                remotePreferences = preferences(pinnedKey),
                uploadedPreferences = emptyList(),
                syncPinnedSources = true,
            ),
        )
    }

    @Test
    fun `restored preference list drops the device-local pinned key`() {
        val stripped = SyncManager.withoutDeviceLocalPinnedSources(
            preferences(pinnedKey, "sync_library_entries"),
            syncPinnedSources = false,
        )

        assertEquals(listOf("sync_library_entries"), stripped.map { it.key })
    }

    @Test
    fun `saved search order applies to non-v2 and full v2 syncs but not v2 deltas`() {
        // Manual/Drive/WebDAV/v1 answers (protocolV2 = false) carry the whole saved-search list,
        // full or not; a full v2 answer does too. A v2 delta lists only changed searches, so its
        // partial order must not be applied.
        assertTrue(SyncManager.savedSearchOrderComplete(protocolV2 = false, full = false))
        assertTrue(SyncManager.savedSearchOrderComplete(protocolV2 = false, full = true))
        assertTrue(SyncManager.savedSearchOrderComplete(protocolV2 = true, full = true))
        assertFalse(SyncManager.savedSearchOrderComplete(protocolV2 = true, full = false))
    }

    @Test
    fun `title filter global and per-source preferences follow their sync section in the upload`() {
        val keys = listOf(
            TitleFilterPreferences.KEY_STRIP_LEADING_BRACKETS,
            TitleFilterPreferences.KEY_STRIP_TRAILING_BRACKETS,
            TitleFilterPreferences.KEY_PATTERNS,
            TitleFilterPreferences.sourceEnabledKey(42L),
            TitleFilterPreferences.sourceConfigKey(42L),
        )
        val globalKeys = keys.take(3)
        val perSourceKeys = keys.drop(3)
        val all = preferences(*keys.toTypedArray())

        val appOnly = SyncManager.filterSyncableAppPreferences(
            filterAppPreferencesBySections(all, appSettings = true, sourceSettings = false),
            syncPinnedSources = false,
        )
        assertEquals(globalKeys, appOnly.map { it.key })

        val sourceOnly = SyncManager.filterSyncableAppPreferences(
            filterAppPreferencesBySections(all, appSettings = false, sourceSettings = true),
            syncPinnedSources = false,
        )
        assertEquals(perSourceKeys, sourceOnly.map { it.key })

        val both = SyncManager.filterSyncableAppPreferences(
            filterAppPreferencesBySections(all, appSettings = true, sourceSettings = true),
            syncPinnedSources = false,
        )
        assertEquals(keys, both.map { it.key })
    }

    @Test
    fun `stale remote per-source title filter does not count as a change when source settings are off`() {
        assertFalse(
            SyncManager.hasSyncPreferenceChanges(
                remotePreferences = preferences(TitleFilterPreferences.sourceConfigKey(42L)),
                uploadedPreferences = emptyList(),
                syncPinnedSources = false,
                appSettings = true,
                sourceSettings = false,
            ),
        )
    }

    @Test
    fun `stale remote global title filter does not count as a change when app settings are off`() {
        assertFalse(
            SyncManager.hasSyncPreferenceChanges(
                remotePreferences = preferences(TitleFilterPreferences.KEY_PATTERNS),
                uploadedPreferences = emptyList(),
                syncPinnedSources = false,
                appSettings = false,
                sourceSettings = true,
            ),
        )
    }

    @Test
    fun `remote per-source title filter change counts when source settings are on`() {
        assertTrue(
            SyncManager.hasSyncPreferenceChanges(
                remotePreferences = preferences(TitleFilterPreferences.sourceConfigKey(42L)),
                uploadedPreferences = emptyList(),
                syncPinnedSources = false,
                appSettings = false,
                sourceSettings = true,
            ),
        )
    }

    @Test
    fun `remote global title filter change counts when app settings are on`() {
        assertTrue(
            SyncManager.hasSyncPreferenceChanges(
                remotePreferences = preferences(TitleFilterPreferences.KEY_PATTERNS),
                uploadedPreferences = emptyList(),
                syncPinnedSources = false,
                appSettings = true,
                sourceSettings = false,
            ),
        )
    }

    @Test
    fun `sync restore options map the app and source settings sections`() {
        val appOnly = SyncManager.syncRestoreOptions(
            SyncSettings(appSettings = true, sourceSettings = false),
            protocolV2 = false,
        )
        assertTrue(appOnly.appSettings)
        assertFalse(appOnly.sourceSettings)

        val sourceOnly = SyncManager.syncRestoreOptions(
            SyncSettings(appSettings = false, sourceSettings = true),
            protocolV2 = false,
        )
        assertFalse(sourceOnly.appSettings)
        assertTrue(sourceOnly.sourceSettings)
    }
}
// KUN <--
