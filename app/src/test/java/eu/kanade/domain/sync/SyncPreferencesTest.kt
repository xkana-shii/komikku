package eu.kanade.domain.sync

import eu.kanade.tachiyomi.data.sync.ItemId
import eu.kanade.tachiyomi.data.sync.PendingMangaDeletion
import eu.kanade.tachiyomi.data.sync.PendingSourceCategoryDeletion
import eu.kanade.tachiyomi.data.sync.SyncedItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.history.service.HistoryTombstoneDeliverability

/**
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1658).
 */
class SyncPreferencesTest {

    private fun syncPreferences(
        syncService: Int,
        // Tombstones are only recorded once the current host is a confirmed v2 server (see
        // SyncPreferences.isSyncYomiV2), so a v2 server is the default for these tests.
        serverSupportsV2: Boolean = true,
        probedHost: String = "https://sync.tachiyomi.org",
        libraryEntries: Boolean = true,
        history: Boolean = true,
    ) = SyncPreferences(
        InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreference("sync_service", syncService, 0),
                InMemoryPreference("__APP_STATE_sync_server_supports_v2", serverSupportsV2, false),
                InMemoryPreference("__APP_STATE_sync_v2_probed_host", probedHost, ""),
                InMemoryPreference("sync_library_entries", libraryEntries, true),
                InMemoryPreference("sync_history", history, true),
            ),
        ),
    )

    @Test
    fun `deleted chapters stay pending until a re-add forgets them`() {
        val prefs = syncPreferences(syncService = 1)

        prefs.rememberDeletedChapters(listOf("a", "b"))
        prefs.forgetDeletedChapters(listOf("a", "c"))

        assertEquals(setOf("b"), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `deleted chapters are not tracked while sync is off`() {
        val prefs = syncPreferences(syncService = 0)

        prefs.rememberDeletedChapters(listOf("a"))

        assertEquals(emptySet<String>(), prefs.pendingDeletedChapterKeys.get())
    }

    // KUN -->
    @Test
    fun `a deleted source category is remembered with the time it was deleted`() {
        val prefs = syncPreferences(syncService = 1)

        prefs.rememberDeletedSourceCategory(7, atSeconds = 1_700_000_000)

        assertEquals(
            listOf(PendingSourceCategoryDeletion(7, 1_700_000_000)),
            prefs.pendingSourceCategoryDeletions(),
        )
    }

    @Test
    fun `deleting a source category again replaces its earlier time`() {
        val prefs = syncPreferences(syncService = 1)

        prefs.rememberDeletedSourceCategory(7, atSeconds = 1_700_000_000)
        prefs.rememberDeletedSourceCategory(7, atSeconds = 1_700_000_900)

        assertEquals(listOf(1_700_000_900L), prefs.pendingSourceCategoryDeletions().map { it.atSeconds })
    }

    @Test
    fun `a source category deletion without a usable time is stamped with the current time`() {
        val prefs = syncPreferences(syncService = 1)

        prefs.rememberDeletedSourceCategory(7, atSeconds = 0)
        prefs.rememberDeletedSourceCategory(8)

        assertEquals(true, prefs.pendingSourceCategoryDeletions().all { (it.atSeconds ?: 0) > 1_700_000_000 })
    }

    @Test
    fun `forgetting source categories works by uid whatever the time stored`() {
        val prefs = syncPreferences(syncService = 1)
        prefs.pendingDeletedSourceCategoryUids.set(setOf("7", "8|1700000000", "9|1700000001"))

        prefs.forgetDeletedSourceCategories(listOf("7", "8"))

        assertEquals(setOf("9"), prefs.pendingSourceCategoryUids())
    }

    @Test
    fun `pinned source sync is off by default`() {
        val prefs = SyncPreferences(InMemoryPreferenceStore())

        assertFalse(prefs.getSyncSettings().syncPinnedSources)
    }

    @Test
    fun `pinned source sync round-trips through the sync settings`() {
        val prefs = SyncPreferences(InMemoryPreferenceStore())
        assertFalse(prefs.getSyncSettings().syncPinnedSources)

        prefs.setSyncSettings(prefs.getSyncSettings().copy(syncPinnedSources = true))
        assertTrue(prefs.getSyncSettings().syncPinnedSources)

        prefs.setSyncSettings(prefs.getSyncSettings().copy(syncPinnedSources = false))
        assertFalse(prefs.getSyncSettings().syncPinnedSources)
    }

    @Test
    fun `pinned source sync is device-local app state`() {
        val prefs = SyncPreferences(InMemoryPreferenceStore())

        assertEquals(
            Preference.appStateKey("sync_pinned_sources"),
            prefs.syncPinnedSources.key(),
        )
        assertTrue(Preference.isAppState(prefs.syncPinnedSources.key()))
    }

    @Test
    fun `cached protocol v2 needs the SyncYomi service and the probed host`() {
        assertTrue(syncPreferences(syncService = 1).isSyncYomiV2())
        assertFalse(syncPreferences(syncService = 2).isSyncYomiV2())
        assertFalse(syncPreferences(syncService = 0).isSyncYomiV2())
        assertFalse(syncPreferences(syncService = 1, serverSupportsV2 = false).isSyncYomiV2())
        assertFalse(syncPreferences(syncService = 1, probedHost = "https://other").isSyncYomiV2())
    }

    @Test
    fun `deleted manga stay pending until the server acknowledges them`() {
        val prefs = syncPreferences(syncService = 1)

        prefs.rememberDeletedManga(listOf(PendingMangaDeletion("1|/a", 500), PendingMangaDeletion("2|/b", 600)))
        prefs.forgetDeletedManga(listOf("1|/a", "3|/c"))

        assertEquals(listOf(PendingMangaDeletion("2|/b", 600)), prefs.pendingMangaDeletions())
    }

    @Test
    fun `a manga deletion keeps the row time it is as new as`() {
        val prefs = syncPreferences(syncService = 1)

        prefs.rememberDeletedManga(listOf(PendingMangaDeletion("1|/a", 1_700_000_000)))

        assertEquals(listOf(PendingMangaDeletion("1|/a", 1_700_000_000)), prefs.pendingMangaDeletions())
    }

    @Test
    fun `a manga deletion queued by an older build is still read`() {
        // The bare key is what every build before the timestamp wrote; losing it would make a peer
        // keep a manga this device deleted.
        val prefs = SyncPreferences(
            InMemoryPreferenceStore(
                sequenceOf(
                    InMemoryPreference("sync_service", 1, 0),
                    InMemoryPreference("__APP_STATE_sync_server_supports_v2", true, false),
                    InMemoryPreference("__APP_STATE_sync_v2_probed_host", "https://sync.tachiyomi.org", ""),
                    InMemoryPreference(
                        "__APP_STATE_sync_pending_deleted_manga_keys",
                        setOf("1|/a", "2|/b"),
                        emptySet<String>(),
                    ),
                ),
            ),
        )

        assertEquals(
            listOf(PendingMangaDeletion("1|/a", null), PendingMangaDeletion("2|/b", null)),
            prefs.pendingMangaDeletions().sortedBy { it.key },
        )
    }

    @Test
    fun `a deletion without a time is still queued, not dropped`() {
        val prefs = syncPreferences(syncService = 1)

        prefs.rememberDeletedManga(listOf(PendingMangaDeletion("1|/a", null)))

        assertEquals(listOf(PendingMangaDeletion("1|/a", null)), prefs.pendingMangaDeletions())
    }

    @Test
    fun `deleted manga are not tracked while sync is off`() {
        assertEquals(
            emptyList<PendingMangaDeletion>(),
            syncPreferences(syncService = 0).also { it.rememberDeletedManga(listOf(PendingMangaDeletion("1|/a", 500))) }
                .pendingMangaDeletions(),
        )
        assertEquals(
            emptyList<PendingMangaDeletion>(),
            syncPreferences(syncService = 3).also { it.rememberDeletedManga(listOf(PendingMangaDeletion("1|/a", 500))) }
                .pendingMangaDeletions(),
        )
        assertEquals(
            emptyList<PendingMangaDeletion>(),
            syncPreferences(syncService = 1, serverSupportsV2 = false)
                .also { it.rememberDeletedManga(listOf(PendingMangaDeletion("1|/a", 500))) }
                .pendingMangaDeletions(),
        )
    }

    @Test
    fun `deleted manga are not tracked while library sync is disabled`() {
        val prefs = syncPreferences(syncService = 1, libraryEntries = false)

        prefs.rememberDeletedManga(listOf(PendingMangaDeletion("1|/a", 500)))

        assertEquals(emptyList<PendingMangaDeletion>(), prefs.pendingMangaDeletions())
    }

    @Test
    fun `forgetting the acknowledged manga keys keeps a key recorded meanwhile pending`() {
        val prefs = syncPreferences(syncService = 1)
        prefs.rememberDeletedManga(listOf(PendingMangaDeletion("1|/a", 500), PendingMangaDeletion("2|/b", 600)))
        val sent = setOf("1|/a", "2|/b")

        // A delete that happens while the deletions request is in flight must survive the clear.
        prefs.rememberDeletedManga(listOf(PendingMangaDeletion("3|/c", 700)))
        prefs.forgetDeletedManga(sent)

        assertEquals(listOf(PendingMangaDeletion("3|/c", 700)), prefs.pendingMangaDeletions())
    }

    @Test
    fun `the synced items start empty and are stored and reset`() {
        val prefs = syncPreferences(syncService = 1)
        assertEquals(emptyMap<ItemId, SyncedItem>(), prefs.syncedItems())

        val items = mapOf(
            ItemId("sy.x", "uid:7") to SyncedItem(version = 3, modifiedAt = 1_700_000_000, content = byteArrayOf(9, 3, 5)),
            ItemId("sy.x", "list") to SyncedItem(version = 2, modifiedAt = 10, content = byteArrayOf()),
        )
        prefs.setSyncedItems(items)
        assertEquals(items, prefs.syncedItems())

        prefs.resetSyncedItems()
        assertEquals(emptyMap<ItemId, SyncedItem>(), prefs.syncedItems())
        // the item store is no longer trusted, so only a full answer re-establishes it
        assertEquals(true, prefs.fullSyncRequested.get())
    }

    @Test
    fun `history tombstones are only deliverable to a confirmed v2 SyncYomi host with history on`() {
        // The gate every removal path consults before queueing a row. Any other answer leaves a
        // marker that no request reads, and that marker blocks its row from a restore, from "clear
        // database" and from a remote chapter deletion.
        assertEquals(
            HistoryTombstoneDeliverability.DELIVERABLE,
            syncPreferences(syncService = 1).historyTombstoneDeliverability(),
        )
        // a disabled section is a verdict: this device does not manage the server's history
        assertEquals(
            HistoryTombstoneDeliverability.UNDELIVERABLE,
            syncPreferences(syncService = 1, history = false).historyTombstoneDeliverability(),
        )
        // another service (or none) owns the server's rows now
        // KNS --> Google Drive keeps them like a v2 host
        listOf(0, 3).forEach { service ->
            // KNS <--
            assertEquals(
                HistoryTombstoneDeliverability.UNDELIVERABLE,
                syncPreferences(syncService = service).historyTombstoneDeliverability(),
            )
        }
        // a host that answered "no" cannot read the `items` shape
        assertEquals(
            HistoryTombstoneDeliverability.UNDELIVERABLE,
            syncPreferences(syncService = 1, serverSupportsV2 = false).historyTombstoneDeliverability(),
        )
    }

    // KNS -->
    @Test
    fun `Google Drive is told what was removed, as far as it is synced`() {
        val prefs = syncPreferences(syncService = 2)
        prefs.rememberDeletedManga(listOf(PendingMangaDeletion("1|/a", 500)))
        prefs.rememberUnlinkedTracker("1|/a\u001f7")

        assertEquals(listOf(PendingMangaDeletion("1|/a", 500)), prefs.pendingMangaDeletions())
        assertEquals(setOf("1|/a\u001f7"), prefs.pendingUnlinkedTrackers())
        assertEquals(HistoryTombstoneDeliverability.DELIVERABLE, prefs.historyTombstoneDeliverability())
        assertEquals(
            HistoryTombstoneDeliverability.UNDELIVERABLE,
            syncPreferences(syncService = 2, history = false).historyTombstoneDeliverability(),
        )
    }
    // KNS <--

    @Test
    fun `an unprobed host is the third answer, not a refusal`() {
        // A changed host (or a fresh install) has no probe result for the host it now points at.
        // That is not the same as "this host cannot take tombstones": the next sync asks before it
        // decides anything, so a sweep driven by this answer must not act on it.
        assertEquals(
            HistoryTombstoneDeliverability.UNKNOWN,
            syncPreferences(syncService = 1, probedHost = "https://other.example")
                .historyTombstoneDeliverability(),
        )
        // the probe belongs to the host it ran against: a confirmed v2 answer for a different host
        // says nothing about this one
        assertEquals(
            HistoryTombstoneDeliverability.UNKNOWN,
            syncPreferences(syncService = 1, serverSupportsV2 = true, probedHost = "")
                .historyTombstoneDeliverability(),
        )
    }
    // KUN <--
}
