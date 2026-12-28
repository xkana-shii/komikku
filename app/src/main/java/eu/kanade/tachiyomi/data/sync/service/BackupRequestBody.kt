package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import komikun.sync.StagedBackup
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSink
import okio.GzipSink
import okio.buffer
import okio.source
import java.io.IOException

/**
 * Streams a [Backup] as a request body instead of encoding it into one byte array first, so a large
 * library cannot exhaust memory while being uploaded.
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1648).
 */
// KUN -->
// The primary constructor is private so a staged file can be streamed instead of a whole Backup;
// the two public constructors keep the previous call sites source-compatible.
internal class BackupRequestBody private constructor(
    private val backup: Backup?,
    private val staged: StagedBackup?,
    private val protoBuf: ProtoBuf,
    private val gzip: Boolean = false,
    // KNS -->
    private val onProgress: (sent: Long, total: Long) -> Unit = { _, _ -> },
    // KNS <--
) : RequestBody() {

    constructor(backup: Backup, protoBuf: ProtoBuf, gzip: Boolean = false) :
        this(backup, null, protoBuf, gzip)

    constructor(
        staged: StagedBackup,
        protoBuf: ProtoBuf,
        gzip: Boolean = false,
        // KNS -->
        onProgress: (sent: Long, total: Long) -> Unit = { _, _ -> },
        // KNS <--
    ) : this(null, staged, protoBuf, gzip, onProgress)
    // KUN <--

    // KUN -->
    // A staged file was written with BackupWriter, so its raw bytes are exactly this body's
    // encoding; metaBytes comes from the staged metadata instead of re-encoding the Backup.
    val metaBytes: ByteArray = staged?.metaBytes(protoBuf)
        ?: protoBuf.encodeToByteArray(Backup.serializer(), backup!!.copy(backupManga = emptyList()))
    // KUN <--

    // KUN -->
    /** True when the body carries no entries and no metadata: nothing to sync. */
    val isEmpty: Boolean
        get() {
            val entries = staged?.entryCount ?: backup!!.backupManga.size
            return entries == 0 && metaBytes.isEmpty()
        }
    // KUN <--

    override fun contentType(): MediaType? = "application/octet-stream".toMediaType()

    override fun contentLength(): Long = -1L

    override fun writeTo(sink: BufferedSink) {
        try {
            if (gzip) {
                GzipSink(sink).buffer().use { writeRecords(it) }
            } else {
                writeRecords(sink)
            }
        } catch (e: OutOfMemoryError) {
            throw IOException("Not enough memory to sync this library", e)
        }
    }

    private fun writeRecords(sink: BufferedSink) {
        // KUN -->
        val stagedFile = staged?.file
        if (stagedFile != null) {
            // Stream the staged file's raw bytes (entry records then metadata) without buffering
            // the whole file; the framing is identical to encoding a whole Backup.
            // KNS -->
            val total = stagedFile.length()
            var sent = 0L
            stagedFile.source().use { input ->
                val chunk = Buffer()
                while (true) {
                    val read = input.read(chunk, PROGRESS_CHUNK_BYTES)
                    if (read == -1L) break
                    sink.write(chunk, read)
                    sent += read
                    onProgress(sent, total)
                }
            }
            // KNS <--
            return
        }
        // KUN <--
        val serializer = MangaChunk.serializer()
        for (manga in backup!!.backupManga) {
            sink.write(protoBuf.encodeToByteArray(serializer, MangaChunk(manga)))
        }
        sink.write(metaBytes)
    }

    @Serializable
    private class MangaChunk(
        @ProtoNumber(1) val manga: BackupManga,
    )

    // KNS -->
    private companion object {
        const val PROGRESS_CHUNK_BYTES = 64L * 1024
    }
    // KNS <--
}
