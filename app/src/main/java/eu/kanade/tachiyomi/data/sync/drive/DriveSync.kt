// KNS -->
package eu.kanade.tachiyomi.data.sync.drive

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem
import eu.kanade.tachiyomi.data.sync.ItemId
import eu.kanade.tachiyomi.data.sync.SettingsItems
import eu.kanade.tachiyomi.data.sync.TOMBSTONE_SAVED_SEARCH
import eu.kanade.tachiyomi.data.sync.fingerprints
import komikun.sync.StagedBackup
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.File

private const val MAX_ATTEMPTS = 3
private const val ROW_SEPARATOR = '\u001f'

internal class DriveSyncRequest(
    val local: StagedBackup,
    val options: SyncSettings,
    val changedSettings: Set<ItemId>,
    val syncedSettings: Map<ItemId, String>,
    val pending: List<BackupDeletedItem>,
    val lastSeq: Long,
    val compareAll: Boolean,
    val deviceId: String,
    /** The restore this device is level with; see [DriveFile.generation]. */
    val generation: String,
)

internal class DriveSyncResult(
    val vault: DriveVault,
    val answer: StagedBackup,
    val file: DriveFile,
    /** The number of the upload this device is level with once it applied [answer]. */
    val seq: Long,
    val sentSettings: Map<ItemId, String>,
    val counts: DriveMergeCounts,
)

/** Merges a library with the Drive file and uploads the result, starting over whenever the file changed meanwhile. */
internal class DriveSync(
    private val vault: DriveVault,
    private val protoBuf: ProtoBuf,
    private val newFile: (String) -> File = { File.createTempFile(it, ".proto") },
    private val onMerge: () -> Unit = {},
    /** Runs once before the Drive file is written. */
    private val beforeUpload: () -> Unit = {},
) {
    fun run(request: DriveSyncRequest): DriveSyncResult {
        var announced = false
        repeat(MAX_ATTEMPTS) {
            val main = vault.main()
            // Another device restored an older copy since this sync began, which the user has to agree to first
            if (main != null && main.generation != request.generation) throw DriveBusyException()
            val seq = maxOf(main?.seq ?: 0, request.lastSeq) + 1
            val merge = (main?.let(vault::download) ?: vault.empty()).use { drive ->
                onMerge()
                merge(request, drive, seq)
            }
            var kept = false
            try {
                if (main != null && !merge.driveChanged) {
                    kept = true
                    return DriveSyncResult(vault, merge.answer, main, main.seq, merge.sentSettings, merge.counts)
                }
                if (!announced) beforeUpload()
                announced = true
                main?.let { vault.keepCopy(it) }
                if (vault.isUnchanged(main)) {
                    val uploaded = vault.upload(main, merge.merged, seq, main?.generation.orEmpty(), request.deviceId)
                    kept = true
                    return DriveSyncResult(vault, merge.answer, uploaded, seq, merge.sentSettings, merge.counts)
                }
            } finally {
                merge.merged.close()
                if (!kept) merge.answer.close()
            }
        }
        throw DriveBusyException()
    }

    private fun merge(request: DriveSyncRequest, drive: StagedBackup, seq: Long): DriveMergeResult {
        val merged = newFile("drive-merged")
        val answer = newFile("drive-answer")
        try {
            val input = DriveMergeInput(
                local = request.local,
                drive = drive,
                options = request.options,
                changedSettings = request.changedSettings,
                syncedSettings = request.syncedSettings,
                pending = request.pending,
                lastSeq = request.lastSeq,
                seq = seq,
                now = vault.now,
                compareAll = request.compareAll,
            )
            return DriveMerge(input, protoBuf).merge(merged, answer)
        } catch (e: Throwable) {
            merged.delete()
            answer.delete()
            throw e
        }
    }
}

/**
 * The saved searches, feeds and extension stores in [backup]. The app keeps no note of deleting one, so a sync
 * compares these with the ones there were after the last sync.
 */
internal fun driveRowsOf(backup: Backup, protoBuf: ProtoBuf): Set<String> = buildSet {
    SettingsItems(extensionStores = backup.backupExtensionStores, savedSearches = backup.backupSavedSearches)
        .fingerprints(protoBuf)
        .keys
        .forEach { add("${it.kind}$ROW_SEPARATOR${it.key}") }
    backup.backupFeeds.forEach { add("$TOMBSTONE_FEED$ROW_SEPARATOR${feedKey(it)}") }
}

internal fun deletedDriveRows(before: Set<String>, now: Set<String>, options: SyncSettings): List<BackupDeletedItem> =
    (before - now).mapNotNull { row ->
        val kind = row.substringBefore(ROW_SEPARATOR)
        val synced = when (kind) {
            TOMBSTONE_EXTENSION_STORE -> options.extensionStores
            TOMBSTONE_SAVED_SEARCH, TOMBSTONE_FEED -> options.savedSearchesFeeds
            else -> false
        }
        if (synced) BackupDeletedItem(kind = kind, key = row.substringAfter(ROW_SEPARATOR)) else null
    }
// KNS <--
