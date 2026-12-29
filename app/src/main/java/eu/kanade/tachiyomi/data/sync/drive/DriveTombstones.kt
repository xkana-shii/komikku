// KNS -->
package eu.kanade.tachiyomi.data.sync.drive

import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem

/** Kinds this app adds to SyncYomi's for the Google Drive file. */
internal const val TOMBSTONE_TRACKING = "tracking"
internal const val TOMBSTONE_FEED = "feed"
internal const val TOMBSTONE_EXTENSION_STORE = "ext_store"

private const val MAX_TOMBSTONES = 50_000

/**
 * The deletions the Drive file remembers, with SyncYomi's rules: a deletion only removes a copy that isn't newer
 * than it, and afterwards only a newer copy (a higher version, or a change made after it) brings the item back.
 *
 * [now] is Google's clock. A deletion or a change from a device whose clock is ahead counts as made now, so it can't
 * win over what other devices do later.
 */
internal class DriveTombstones(
    stored: List<BackupDeletedItem>,
    pending: List<BackupDeletedItem>,
    private val lastSeq: Long,
    private val seq: Long,
    private val now: Long,
) {
    private val tombstones = LinkedHashMap<Pair<String, String>, BackupDeletedItem>()
    private val pendingByKey = LinkedHashMap<Pair<String, String>, BackupDeletedItem>()

    /** The deletions that hit something this device still has. */
    val answer = mutableListOf<BackupDeletedItem>()

    var changed = false
        private set
    var buried = 0
        private set

    init {
        stored.forEach { tombstones[it.kind to it.key] = it }
        pending.forEach { pendingByKey[it.kind to it.key] = it }
    }

    fun clamp(seconds: Long): Long = minOf(seconds, now)

    /** Applies this device's own deletion of a copy Drive holds. */
    fun bury(kind: String, key: String, version: Long = 0, modifiedAt: Long = 0): Boolean {
        val deletion = pendingByKey[kind to key] ?: return false
        val at = if (deletion.at > 0) clamp(deletion.at) else now
        if (clamp(modifiedAt) > at) return false
        tombstones[kind to key] = BackupDeletedItem(kind = kind, key = key, seq = seq, at = at, version = version)
        changed = true
        buried++
        return true
    }

    /** Whether a copy this device uploads, which Drive doesn't hold, is new or back rather than deleted elsewhere. */
    fun admit(kind: String, key: String, version: Long, modifiedAt: Long): Boolean {
        val tombstone = tombstones[kind to key] ?: return true
        if (version > tombstone.version || clamp(modifiedAt) > tombstone.at) {
            revive(kind, key)
            return true
        }
        answer += tombstone.copy(at = maxOf(tombstone.at, modifiedAt + 1))
        return false
    }

    /** [admit] for items without a version: a device that already saw the deletion added the item again since. */
    fun admitUnversioned(kind: String, key: String): Boolean {
        val tombstone = tombstones[kind to key] ?: return true
        if (tombstone.seq <= lastSeq) {
            revive(kind, key)
            return true
        }
        answer += tombstone
        return false
    }

    private fun revive(kind: String, key: String) {
        tombstones.remove(kind to key)
        changed = true
    }

    /** Everything to keep, dropping the oldest when there are too many. */
    fun remaining(): List<BackupDeletedItem> =
        if (tombstones.size <= MAX_TOMBSTONES) {
            tombstones.values.toList()
        } else {
            tombstones.values.sortedByDescending { it.seq }.take(MAX_TOMBSTONES)
        }
}
// KNS <--
