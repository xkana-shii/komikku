package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.BackupSyncItem
import java.security.MessageDigest
import java.util.Base64

/**
 * SY-specific file
 *
 * The records of what this device last synced as a client-defined item, and what it has to send next.
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1723), without the source-category item kinds: the
 * item store is groundwork here, so the record bookkeeping is what lands.
 *
 * An item's content is compared by fingerprint — a digest of the payload, because a payload can be a
 * whole protobuf — so an answer that echoes what was sent is recognised without keeping the payload.
 */
private const val ENTRY_SEPARATOR = ';'

/** What identifies one item in the server's store. */
internal data class ItemId(val kind: String, val key: String)

/** What was last synced for an item: the server's version, when it changed, and the payload digest. */
internal class SyncedItem(
    val version: Long,
    val modifiedAt: Long,
    val content: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is SyncedItem &&
            version == other.version &&
            modifiedAt == other.modifiedAt &&
            content.contentEquals(other.content)

    override fun hashCode(): Int = listOf(version, modifiedAt, content.contentHashCode()).hashCode()

    override fun toString(): String = "SyncedItem(version=$version, modifiedAt=$modifiedAt, content=${content.size} bytes)"
}

/**
 * The content an item is compared by. Every kind is compared by the digest of its payload, except
 * the source-category order item: its payload is itself the record of what was synced, so it is kept
 * whole (upstream TachiyomiSY does the same in `fingerprint`).
 */
internal fun fingerprint(id: ItemId, payload: ByteArray): ByteArray =
    if (id == SOURCE_CATEGORY_ORDER_ID) payload else MessageDigest.getInstance("SHA-256").digest(payload)

/**
 * What to send this run: nothing new keeps the stored version and time (so the server sees the same
 * item again), a changed payload is the next version stamped now, and an item never synced starts at
 * version one.
 */
internal fun nextToSend(stored: SyncedItem?, content: ByteArray, now: Long, firstModifiedAt: Long = now): SyncedItem =
    when {
        stored == null -> SyncedItem(version = 1, modifiedAt = firstModifiedAt, content = content)
        stored.content.contentEquals(content) -> stored
        else -> SyncedItem(version = stored.version + 1, modifiedAt = now, content = content)
    }

internal fun BackupSyncItem.toSyncedItem() = SyncedItem(version, modifiedAt, fingerprint(id(), payload))

internal fun BackupSyncItem.isEchoOf(sent: SyncedItem?): Boolean =
    sent != null && sent.version == version && sent.content.contentEquals(fingerprint(id(), payload))

internal fun BackupSyncItem.id() = ItemId(kind, key)

/**
 * The records after a run: the answer wins over what was sent, which wins over what was stored, and a
 * record whose item no longer exists here is dropped.
 */
internal fun settledSyncedItems(
    stored: Map<ItemId, SyncedItem>,
    sent: Map<ItemId, SyncedItem>,
    answer: List<BackupSyncItem>,
    isLive: (ItemId) -> Boolean,
): Map<ItemId, SyncedItem> {
    val answered = answer.filter { isLive(it.id()) }.associate { it.id() to it.toSyncedItem() }
    return (stored + sent + answered).filterKeys(isLive)
}

internal fun Map<ItemId, SyncedItem>.encodeEntries(): Set<String> = mapTo(mutableSetOf()) { (id, item) ->
    listOf(id.kind, id.key, item.version, item.modifiedAt, Base64.getEncoder().encodeToString(item.content))
        .joinToString("$ENTRY_SEPARATOR")
}

/** Reads the stored records; an entry that cannot be read is skipped rather than failing the sync. */
internal fun decodeSyncedItems(entries: Set<String>): Map<ItemId, SyncedItem> = entries.mapNotNull { entry ->
    val parts = entry.split(ENTRY_SEPARATOR, limit = 5)
    if (parts.size != 5) return@mapNotNull null
    val version = parts[2].toLongOrNull() ?: return@mapNotNull null
    val modifiedAt = parts[3].toLongOrNull() ?: return@mapNotNull null
    val payload = try {
        Base64.getDecoder().decode(parts[4])
    } catch (_: IllegalArgumentException) {
        return@mapNotNull null
    }
    ItemId(parts[0], parts[1]) to SyncedItem(version, modifiedAt, payload)
}.toMap()
