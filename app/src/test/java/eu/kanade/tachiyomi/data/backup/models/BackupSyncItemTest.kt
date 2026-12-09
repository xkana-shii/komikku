package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The client-defined sync items travel in the backup envelope. Ported from TachiyomiSY
 * (jobobby04/TachiyomiSY#1723) at upstream SY's own field number: what these catch is an item
 * written at a fork or SyncYomi number (invisible to a server that implements SY's schema, or a
 * collision with a field that is already shipped) and a payload that does not survive the round
 * trip.
 */
class BackupSyncItemTest {

    @Test
    fun `an item is written at upstream SY's field 11001`() {
        val backup = Backup(syncItems = listOf(BackupSyncItem(kind = "sy.x", key = "uid:1")))

        val bytes = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)

        assertTrue(bytes.containsSequence(ITEMS_FIELD_KEY))
    }

    @Test
    fun `an item survives a protobuf round trip`() {
        val backup = Backup(
            syncItems = listOf(
                BackupSyncItem("sy.source_category", "uid:7", version = 3, modifiedAt = 1_760_000_000, payload = byteArrayOf(1, 2, 3)),
                BackupSyncItem("sy.other", "k"),
            ),
        )

        val bytes = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)
        val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes)

        assertEquals(backup.syncItems, decoded.syncItems)
    }

    @Test
    fun `a backup without items writes no item field`() {
        val bytes = ProtoBuf.encodeToByteArray(Backup.serializer(), Backup())

        assertTrue(!bytes.containsSequence(ITEMS_FIELD_KEY))
        assertEquals(emptyList<BackupSyncItem>(), ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes).syncItems)
    }

    private fun ByteArray.containsSequence(sequence: ByteArray): Boolean =
        indices.any { start -> sequence.indices.all { offset -> getOrNull(start + offset) == sequence[offset] } }

    private companion object {
        // (11001 shl 3) or 2 = 88010, the length-delimited field header of `repeated BackupSyncItem = 11001`
        val ITEMS_FIELD_KEY = byteArrayOf(0xCA.toByte(), 0xAF.toByte(), 0x05)
    }
}
