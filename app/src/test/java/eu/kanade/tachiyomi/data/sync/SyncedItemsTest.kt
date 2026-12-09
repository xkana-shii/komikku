package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.BackupSyncItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1723). What these catch: a changed item re-sent with
 * its old version (the server would treat it as unchanged), an echo recorded as a new local change
 * (which then never converges), and records that do not survive being stored as preference entries.
 */
class SyncedItemsTest {

    private val id = ItemId("sy.x", "k")
    private val payload = byteArrayOf(1, 2, 3)

    @Test
    fun `an item never synced starts at version one with its first time`() {
        assertEquals(
            SyncedItem(1, 500, fingerprint(id, payload)),
            nextToSend(stored = null, content = fingerprint(id, payload), now = 9_000, firstModifiedAt = 500),
        )
    }

    @Test
    fun `an item that equals the stored one is sent again with the stored version and time`() {
        val stored = SyncedItem(version = 4, modifiedAt = 100, content = fingerprint(id, payload))

        assertEquals(stored, nextToSend(stored, fingerprint(id, byteArrayOf(1, 2, 3)), now = 9_000))
    }

    @Test
    fun `an item that differs from the stored one is the next version with the current time`() {
        val stored = SyncedItem(version = 4, modifiedAt = 100, content = fingerprint(id, payload))

        assertEquals(
            SyncedItem(5, 9_000, fingerprint(id, byteArrayOf(9))),
            nextToSend(stored, fingerprint(id, byteArrayOf(9)), now = 9_000),
        )
    }

    @Test
    fun `an answer replaces what was stored and what was sent`() {
        val stored = mapOf(id to SyncedItem(1, 10, fingerprint(id, payload)))
        val sent = mapOf(id to SyncedItem(2, 20, fingerprint(id, byteArrayOf(2))))
        val answered = BackupSyncItem("sy.x", "k", 5, 50, byteArrayOf(5))

        val settled = settledSyncedItems(stored, sent, listOf(answered)) { true }

        assertEquals(SyncedItem(5, 50, fingerprint(id, byteArrayOf(5))), settled.getValue(id))
    }

    @Test
    fun `items the device no longer has are dropped from the records`() {
        val gone = ItemId("sy.x", "gone")
        val kept = ItemId("sy.x", "kept")
        val stored = mapOf(gone to SyncedItem(1, 1, fingerprint(id, payload)), kept to SyncedItem(1, 1, fingerprint(id, payload)))

        val settled = settledSyncedItems(stored, emptyMap(), emptyList()) { it == kept }

        assertEquals(setOf(kept), settled.keys)
    }

    @Test
    fun `an answer for an item the device does not have is not recorded`() {
        val answer = listOf(BackupSyncItem("sy.other", "k", 5, 50, byteArrayOf(5)))

        assertEquals(emptyMap<ItemId, SyncedItem>(), settledSyncedItems(emptyMap(), emptyMap(), answer) { false })
    }

    @Test
    fun `records survive being stored as preference entries`() {
        val items = mapOf(
            id to SyncedItem(3, 1_700_000_000, byteArrayOf(0, 1, 127, -1)),
            ItemId("sy.y", "k2") to SyncedItem(1, 5, byteArrayOf()),
        )

        assertEquals(items, decodeSyncedItems(items.encodeEntries()))
    }

    @Test
    fun `entries that cannot be read are skipped`() {
        val good = id to SyncedItem(3, 4, byteArrayOf(1))
        val entries = mapOf(good).encodeEntries() + setOf("garbage", "a;b;x;1;AA==", "a;b;1;y;AA==", "a;b;1;1;!!!")

        assertEquals(mapOf(good), decodeSyncedItems(entries))
    }

    @Test
    fun `a payload is fingerprinted by its digest`() {
        assertEquals(32, fingerprint(id, byteArrayOf(1, 2, 3)).size)
        assertEquals(fingerprint(id, byteArrayOf(1)).toList(), fingerprint(id, byteArrayOf(1)).toList())
        assertEquals(false, fingerprint(id, byteArrayOf(1)).contentEquals(fingerprint(id, byteArrayOf(2))))
    }

    @Test
    fun `an answered item with the version and payload that was sent is an echo`() {
        val answered = BackupSyncItem(id.kind, id.key, 4, 999, byteArrayOf(1, 2))
        val sent = SyncedItem(4, 100, fingerprint(id, byteArrayOf(1, 2)))

        assertEquals(true, answered.isEchoOf(sent))
    }

    @Test
    fun `an answered item with another version or payload or nothing sent is not an echo`() {
        val answered = BackupSyncItem(id.kind, id.key, 4, 100, byteArrayOf(1, 2))

        assertEquals(false, answered.isEchoOf(SyncedItem(3, 100, fingerprint(id, byteArrayOf(1, 2)))))
        assertEquals(false, answered.isEchoOf(SyncedItem(4, 100, fingerprint(id, byteArrayOf(9)))))
        assertEquals(false, answered.isEchoOf(null))
    }
}
