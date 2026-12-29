// KNS -->
package eu.kanade.tachiyomi.data.sync.drive

import eu.kanade.tachiyomi.data.sync.preSyncBackupsToKeep
import eu.kanade.tachiyomi.data.sync.service.BackupRequestBody
import komikun.sync.InvalidStagedBackupException
import komikun.sync.StagedBackup
import komikun.sync.SyncLimitExceededException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import okio.buffer
import okio.sink
import java.io.File
import java.io.IOException
import java.security.MessageDigest

private const val PROPERTY_DEVICE = "deviceId"
private const val PROPERTY_SEQ = "seq"
private const val PROPERTY_GENERATION = "generation"
private const val PROPERTY_RESTORED_BY = "restoredBy"
private const val PROPERTY_SAVED_AT = "savedAt"
private const val COPY_PREFIX = "sync_copy_"
private const val RECORDS_NAME = "sync_records.json"
private const val MAX_COPIES = 10
private const val COPY_INTERVAL_SECONDS = 15 * 60L
private const val MAX_LOG_ENTRIES = 200

/** The Drive file can't be read as a library, so it must not be merged with or written over. */
internal class DriveDamagedException(cause: Throwable) : IOException(cause)

/** Other devices kept changing the Drive file while this one was merging. */
internal class DriveBusyException : IOException()

internal val DriveFile.seq: Long get() = properties[PROPERTY_SEQ]?.toLongOrNull() ?: 0
internal val DriveFile.generation: String get() = properties[PROPERTY_GENERATION].orEmpty()
internal val DriveFile.restoredBy: String get() = properties[PROPERTY_RESTORED_BY].orEmpty()
internal val DriveFile.savedAt: Long get() = properties[PROPERTY_SAVED_AT]?.toLongOrNull() ?: (createdAt / 1000)

@Serializable
internal data class DriveDevice(val id: String, val name: String, val lastSync: Long, val seq: Long)

@Serializable
internal data class DriveLogEntry(
    val at: Long,
    val deviceId: String,
    val deviceName: String,
    val kind: String = KIND_SYNC,
    val added: Int = 0,
    val updated: Int = 0,
    val removed: Int = 0,
    val received: Int = 0,
) {
    companion object {
        const val KIND_SYNC = "sync"
        const val KIND_RESTORE = "restore"
        const val KIND_REPLACE = "replace"
    }
}

@Serializable
internal data class DriveRecords(
    val devices: List<DriveDevice> = emptyList(),
    val log: List<DriveLogEntry> = emptyList(),
)

/** This app's files in the user's Google Drive: the synced library, its older copies and the sync log. */
internal class DriveVault(
    private val storage: DriveStorage,
    private val mainName: String,
    private val protoBuf: ProtoBuf,
    private val newFile: (String) -> File = { File.createTempFile(it, ".proto") },
) {
    private val json = Json { ignoreUnknownKeys = true }

    val now: Long get() = storage.now

    /** The oldest one, which every device agrees on should two have created it at once. */
    fun main(): DriveFile? = storage.list().filter { it.name == mainName }.minByOrNull { it.createdAt }

    fun copies(): List<DriveFile> = storage.list().copies()

    private fun List<DriveFile>.copies() = filter { it.name.startsWith(COPY_PREFIX) }.sortedByDescending { it.savedAt }

    /** An empty library, for when Drive has none yet. */
    fun empty(): StagedBackup = StagedBackup.fromProtobufFile(newFile("drive-empty"), protoBuf)

    fun download(file: DriveFile): StagedBackup {
        val wireFile = newFile("drive-pull")
        val target = newFile("drive-remote")
        try {
            downloadChecked(file, wireFile)
            return StagedBackup.fromWireFile(wireFile, target, protoBuf)
        } catch (e: Throwable) {
            target.delete()
            throw if (e is InvalidStagedBackupException || e is SyncLimitExceededException) DriveDamagedException(e) else e
        } finally {
            wireFile.delete()
        }
    }

    /** Saves [file] to [target] as it is, once it matches what Drive says it holds. */
    fun downloadChecked(file: DriveFile, target: File) {
        storage.download(file.id, target)
        if (file.md5 != null && target.md5() != file.md5) throw IOException("The download from Google Drive is incomplete")
    }

    /** Whether the Drive file is still the one that was read. */
    fun isUnchanged(read: DriveFile?): Boolean {
        val current = main()
        return current?.id == read?.id && current?.md5 == read?.md5 && current?.seq == read?.seq &&
            current?.generation == read?.generation
    }

    fun upload(
        current: DriveFile?,
        content: StagedBackup,
        seq: Long,
        generation: String,
        deviceId: String,
        restoredBy: String? = null,
    ): DriveFile {
        val body = BackupRequestBody(content, protoBuf, gzip = true)
        check(!body.isEmpty) { "Refusing to upload an empty library" }
        val wireFile = newFile("drive-push")
        try {
            wireFile.sink().buffer().use { body.writeTo(it) }
            val properties = buildMap {
                put(PROPERTY_DEVICE, deviceId)
                put(PROPERTY_SEQ, seq.toString())
                put(PROPERTY_GENERATION, generation)
                restoredBy?.let { put(PROPERTY_RESTORED_BY, it.take(MAX_NAME_LENGTH)) }
            }
            val uploaded = storage.upload(current?.id, mainName, wireFile, properties)
            if (uploaded.md5 != null && uploaded.md5 != wireFile.md5()) {
                throw IOException("Google Drive didn't store the whole library")
            }
            return uploaded
        } finally {
            wireFile.delete()
        }
    }

    /**
     * Keeps [main] as an older copy before it is written over. Syncs close together share one, so ten quick syncs
     * don't push out every copy from before them.
     */
    fun keepCopy(main: DriveFile, force: Boolean = false) {
        val copies = copies()
        val newest = copies.firstOrNull()?.savedAt ?: 0
        if (!force && storage.now - newest in 0 until COPY_INTERVAL_SECONDS) return
        val properties = main.properties + (PROPERTY_SAVED_AT to storage.now.toString())
        storage.copy(main.id, "$COPY_PREFIX${storage.now}.proto.gz", properties)
        copies.drop(MAX_COPIES - 1).forEach { storage.delete(it.id) }
    }

    fun records(): DriveRecords {
        val file = storage.list().filter { it.name == RECORDS_NAME }.minByOrNull { it.createdAt } ?: return DriveRecords()
        return readRecords(file)
    }

    private fun readRecords(file: DriveFile): DriveRecords {
        val target = newFile("drive-records")
        return try {
            storage.download(file.id, target)
            json.decodeFromString(target.readText())
        } catch (e: SerializationException) {
            DriveRecords()
        } finally {
            target.delete()
        }
    }

    fun record(device: DriveDevice, entry: DriveLogEntry) {
        val file = storage.list().filter { it.name == RECORDS_NAME }.minByOrNull { it.createdAt }
        val records = file?.let(::readRecords) ?: DriveRecords()
        val updated = DriveRecords(
            devices = (records.devices.filterNot { it.id == device.id } + device).sortedByDescending { it.lastSync },
            log = (listOf(entry) + records.log).take(MAX_LOG_ENTRIES),
        )
        val content = newFile("drive-records")
        try {
            content.writeText(json.encodeToString(updated))
            storage.upload(file?.id, RECORDS_NAME, content, emptyMap())
        } finally {
            content.delete()
        }
    }

    fun saveBackup(name: String, content: File) =
        storage.saveVisible(VISIBLE_FOLDER, name, content, ::preSyncBackupsToKeep)

    /** Deletes the library, its copies and the log; false when there was nothing. */
    fun purge(): Boolean {
        val files = storage.list().filter {
            it.name == mainName || it.name.startsWith(COPY_PREFIX) || it.name == RECORDS_NAME
        }
        files.forEach { storage.delete(it.id) }
        return files.isNotEmpty()
    }

    private companion object {
        /** Drive allows 124 bytes for a property and its name together. */
        const val MAX_NAME_LENGTH = 24
        const val VISIBLE_FOLDER = "Komikku backups"
    }
}

private fun File.md5(): String {
    val digest = MessageDigest.getInstance("MD5")
    inputStream().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
// KNS <--
