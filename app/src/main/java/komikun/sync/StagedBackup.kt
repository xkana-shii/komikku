package komikun.sync

import eu.kanade.tachiyomi.data.backup.BackupReader
import eu.kanade.tachiyomi.data.backup.BackupReaderLimitException
import eu.kanade.tachiyomi.data.backup.BackupWriter
import eu.kanade.tachiyomi.data.backup.InvalidBackupStreamException
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import komikun.hitomi.HitomiIdentity
import komikun.hitomi.canonicalizeHitomiBackupManga
import komikun.hitomi.coalesceHitomiBackupMangas
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import okio.gzip
import okio.sink
import okio.source
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wire-size caps for the staged sync backup pipeline. A staged backup is a plain protobuf file in
 * the same wire format [BackupWriter]/[BackupReader] use (entry records followed by the metadata
 * fields), so a whole-library sync can stream it from disk instead of holding every entry in
 * memory.
 */
internal const val MAX_SYNC_WIRE_BYTES = 256L * 1024 * 1024
internal const val MAX_SYNC_EXPANDED_BYTES = 256L * 1024 * 1024
internal const val MAX_SYNC_ENTRY_BYTES = 64L * 1024 * 1024
internal const val MAX_SYNC_METADATA_BYTES = 64L * 1024 * 1024

/**
 * Cap on how many entries one Hitomi duplicate identity group may buffer. A group larger than
 * this is pathological (a hostile or corrupt payload repeating one identity); coalescing would
 * otherwise buffer it without bound.
 */
internal const val MAX_SYNC_DUPLICATE_GROUP_ENTRIES = 10_000

/** Size caps enforced while staging, reading or inflating a sync backup. */
internal data class BackupLimits(
    val maxTotalBytes: Long = MAX_SYNC_WIRE_BYTES,
    val maxEntryBytes: Long = MAX_SYNC_ENTRY_BYTES,
    val maxMetadataBytes: Long = MAX_SYNC_METADATA_BYTES,
    val maxDuplicateGroupEntries: Int = MAX_SYNC_DUPLICATE_GROUP_ENTRIES,
)

/** Thrown when a staged backup, its wire file or one part of it exceeds a [BackupLimits] cap. */
internal class SyncLimitExceededException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Thrown when a staged backup or sync wire payload is not a well-formed backup stream: malformed
 * or truncated protobuf, or a corrupt gzip stream. A payload-format problem, not a limit or disk
 * failure, so services can tell an invalid remote format apart from staging failures.
 */
internal class InvalidStagedBackupException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Thrown when a local file write of a sync payload fails — opening the destination, writing a
 * chunk or flushing the tail. A local disk problem (a full disk, a permission issue) rather than
 * a connectivity failure: the same bytes would fail to land on disk again, so the retry and
 * outcome classification layers must not treat it as transient.
 */
internal class SyncDiskWriteException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * A raw plain-protobuf backup file staged on disk: [entryCount] entry records followed by the
 * metadata fields, wire-compatible with [BackupWriter]/[BackupReader] and with encoding a whole
 * [Backup]. [metadata] holds everything except the manga entries, so an upload can stream the file
 * bytes ([BackupRequestBody]) without ever materializing the library.
 *
 * The file is owned by this instance and deleted by [close] unless it was created with
 * `owned = false`; [close] is idempotent.
 */
internal class StagedBackup(
    val file: File,
    val metadata: Backup,
    val entryCount: Int,
    private val protoBuf: ProtoBuf,
    private val limits: BackupLimits,
    private val owned: Boolean,
) : Closeable {

    init {
        require(metadata.backupManga.isEmpty()) { "Staged metadata must not carry manga entries" }
    }

    private val closed = AtomicBoolean(false)

    /** Streams the entries one at a time; nothing but a single entry is ever held. */
    fun entries(): Flow<BackupManga> = flow {
        mapReaderExceptions {
            file.source().buffer().use { source ->
                val reader = newReader(source)
                while (reader.nextEntry()) {
                    emit(reader.readEntry())
                }
            }
        }
    }

    /** Blocking sequential counterpart of [entries]: [block] sees each entry exactly once. */
    fun readEntries(block: (BackupManga) -> Unit) {
        mapReaderExceptions {
            file.source().buffer().use { source ->
                val reader = newReader(source)
                while (reader.nextEntry()) {
                    block(reader.readEntry())
                }
            }
        }
    }

    // KNS -->
    /** [readEntries] decoding each entry with [deserializer], which skips the fields it doesn't declare. */
    fun <T> readEntries(deserializer: DeserializationStrategy<T>, block: (T) -> Unit) {
        mapReaderExceptions {
            file.source().buffer().use { source ->
                val reader = newReader(source)
                while (reader.nextEntry()) {
                    block(reader.readEntry(deserializer))
                }
            }
        }
    }
    // KNS <--

    /** The metadata fields alone, encoded without any manga entry. */
    fun metaBytes(protoBuf: ProtoBuf): ByteArray =
        protoBuf.encodeToByteArray(Backup.serializer(), metadata)

    /** Streaming copy to [destination] through a temp file in the destination's directory. */
    fun copyTo(destination: File) {
        val parent = destination.absoluteFile.parentFile
            ?: throw IOException("Destination has no parent directory: $destination")
        parent.mkdirs()
        val temp = File.createTempFile(destination.name, ".tmp", parent)
        try {
            file.source().buffer().use { input ->
                temp.sink().buffer().use { output ->
                    output.writeAll(input)
                }
            }
            if (!temp.renameTo(destination)) {
                throw IOException("Failed to move staged backup to $destination")
            }
        } catch (e: Throwable) {
            discardOnFailure(temp, destination)
            throw e
        }
    }

    /**
     * Produces a coalesced staged file with the exact semantics and order of
     * [coalesceHitomiBackupMangas]: duplicate Hitomi groups are buffered (only for duplicate
     * identities, capped at [BackupLimits.maxDuplicateGroupEntries]), each group is merged, and the
     * merged entry occupies the first occurrence's position while later duplicates of the identity
     * are skipped. Unique legacy/internal Hitomi entries are canonicalized with
     * [canonicalizeHitomiBackupManga] and non-Hitomi entries pass through. A file without any
     * Hitomi entry is copied raw.
     *
     * The source file is read in three bounded passes (duplicate identities, group merging,
     * ordered write), so only duplicate groups are ever held in memory.
     */
    fun coalesceTo(
        destination: File,
        protoBuf: ProtoBuf,
        completeChapterList: Boolean,
        limits: BackupLimits = BackupLimits(),
    ): StagedBackup {
        var temp: File? = null
        try {
            // Pass 1: count entries, capture the metadata and find the duplicate Hitomi identities.
            var hasHitomi = false
            val duplicateIdentities = HashSet<Pair<Long, String>>()
            val seen = HashSet<Pair<Long, String>>()
            var entryCount = 0
            if (file.length() > limits.maxTotalBytes) {
                throw SyncLimitExceededException("Staged backup exceeds ${limits.maxTotalBytes} bytes")
            }
            val metadata: Backup = mapReaderExceptions {
                file.source().buffer().use { source ->
                    val reader = newReader(source, limits)
                    while (reader.nextEntry()) {
                        val identity = reader.readEntry(EntryIdentity.serializer())
                        if (HitomiIdentity.isHitomiSourceId(identity.source)) {
                            hasHitomi = true
                            val normalized = HitomiIdentity.normalizeIdentity(identity.source, identity.url)
                            if (!seen.add(normalized)) duplicateIdentities += normalized
                        }
                        entryCount++
                    }
                    reader.readMetadata()
                }
            }
            if (!hasHitomi) {
                // No Hitomi entry needs normalization or merging: the raw bytes are already the
                // coalesced encoding.
                copyTo(destination)
                return StagedBackup(destination, metadata, entryCount, protoBuf, limits, owned = true)
            }

            // Pass 2: buffer only the duplicate-identity entries and merge each group.
            val merged = mergeDuplicateGroups(file, protoBuf, duplicateIdentities, completeChapterList, limits)

            // Pass 3: write in the original order; a merged entry takes the first occurrence's slot
            // and later duplicates of its identity are skipped.
            val parent = destination.absoluteFile.parentFile
                ?: throw IOException("Destination has no parent directory: $destination")
            parent.mkdirs()
            val stagedTemp = File.createTempFile(destination.name, ".tmp", parent)
            temp = stagedTemp
            var written = 0
            var total = 0L
            stagedTemp.sink().buffer().use { sink ->
                val writer = BackupWriter(sink, protoBuf)
                mapReaderExceptions {
                    file.source().buffer().use { source ->
                        val reader = newReader(source, limits)
                        val seenIdentities = HashSet<Pair<Long, String>>()
                        while (reader.nextEntry()) {
                            var entry = reader.readEntry()
                            if (HitomiIdentity.isHitomiSourceId(entry.source)) {
                                val identity = HitomiIdentity.normalizeIdentity(entry.source, entry.url)
                                if (identity in duplicateIdentities) {
                                    if (!seenIdentities.add(identity)) continue
                                    entry = merged.getValue(identity)
                                } else {
                                    entry = canonicalizeHitomiBackupManga(entry)
                                }
                            }
                            total += writeLimitedEntry(writer, protoBuf, entry, limits)
                            written++
                        }
                    }
                }
                val metaBytes = encodeMetadata(metadata, protoBuf, limits)
                checkTotalBytes(total + metaBytes.size, limits)
                sink.write(metaBytes)
            }
            return promote(stagedTemp, destination, metadata, written, protoBuf, limits)
        } catch (e: Throwable) {
            discardOnFailure(temp, destination)
            throw e
        }
    }

    private fun newReader(source: BufferedSource, limits: BackupLimits = this.limits): BackupReader =
        BackupReader(source, protoBuf, limits.maxEntryBytes, limits.maxMetadataBytes)

    override fun close() {
        if (owned && closed.compareAndSet(false, true)) {
            file.delete()
        }
    }

    companion object {

        // 0x1f8b is the gzip magic bytes, big-endian like okio's readShort
        private const val GZIP_MAGIC: Short = 0x1f8b

        /** The only fields the duplicate-identity scan needs from one entry. */
        @Serializable
        private class EntryIdentity(
            @ProtoNumber(1) val source: Long = 0,
            @ProtoNumber(2) val url: String = "",
        )

        /**
         * Stages a whole [backup] as entries plus metadata at [destination], wire-compatible with
         * encoding [backup] as one [Backup].
         */
        fun stageBackup(
            backup: Backup,
            destination: File,
            protoBuf: ProtoBuf,
            limits: BackupLimits = BackupLimits(),
        ): StagedBackup {
            var temp: File? = null
            try {
                val parent = destination.absoluteFile.parentFile
                    ?: throw IOException("Destination has no parent directory: $destination")
                parent.mkdirs()
                val stagedTemp = File.createTempFile(destination.name, ".tmp", parent)
                temp = stagedTemp
                val metadata = backup.copy(backupManga = emptyList())
                val metaBytes = encodeMetadata(metadata, protoBuf, limits)
                var total = 0L
                stagedTemp.sink().buffer().use { sink ->
                    val writer = BackupWriter(sink, protoBuf)
                    backup.backupManga.forEach { total += writeLimitedEntry(writer, protoBuf, it, limits) }
                    checkTotalBytes(total + metaBytes.size, limits)
                    sink.write(metaBytes)
                }
                return promote(stagedTemp, destination, metadata, backup.backupManga.size, protoBuf, limits)
            } catch (e: Throwable) {
                discardOnFailure(temp, destination)
                throw e
            }
        }

        /** Wraps an existing on-disk protobuf backup file, scanning it for metadata and entry count. */
        fun fromProtobufFile(
            file: File,
            protoBuf: ProtoBuf,
            owned: Boolean = true,
            limits: BackupLimits = BackupLimits(),
        ): StagedBackup {
            if (!file.isFile) throw IOException("Not a staged backup file: $file")
            val (metadata, entryCount) = scan(file, protoBuf, limits)
            return StagedBackup(file, metadata, entryCount, protoBuf, limits, owned)
        }

        /**
         * Stages a sync wire file: detects gzip by its magic bytes and inflates or copies it to
         * [destination] streaming, bounded by [wireLimitBytes] (compressed input) and
         * [expandedLimitBytes] (decompressed output). Malformed or truncated input throws an
         * [IOException]. The wire file is deleted after a successful staging when [deleteWireFile].
         */
        fun fromWireFile(
            wireFile: File,
            destination: File,
            protoBuf: ProtoBuf,
            wireLimitBytes: Long = MAX_SYNC_WIRE_BYTES,
            expandedLimitBytes: Long = MAX_SYNC_EXPANDED_BYTES,
            deleteWireFile: Boolean = true,
            limits: BackupLimits = BackupLimits(),
        ): StagedBackup {
            var temp: File? = null
            try {
                if (!wireFile.isFile) throw IOException("Not a wire file: $wireFile")
                val parent = destination.absoluteFile.parentFile
                    ?: throw IOException("Destination has no parent directory: $destination")
                parent.mkdirs()
                val stagedTemp = File.createTempFile(destination.name, ".tmp", parent)
                temp = stagedTemp
                wireFile.source().buffer().use { wire ->
                    val peeked = wire.peek()
                    val isGzip = peeked.request(2L) && peeked.readShort() == GZIP_MAGIC
                    val counted = CountingSource(wire, wireLimitBytes, "Wire file")
                    val expanded: BufferedSource = if (isGzip) {
                        CountingSource(counted.gzip(), expandedLimitBytes, "Decompressed wire file").buffer()
                    } else {
                        CountingSource(counted, expandedLimitBytes, "Wire file").buffer()
                    }
                    stagedTemp.sink().buffer().use { sink ->
                        expanded.use { source ->
                            copyExpandedWire(source, sink, isGzip)
                        }
                    }
                }
                val (metadata, entryCount) = scan(stagedTemp, protoBuf, limits)
                if (deleteWireFile) wireFile.delete()
                return promote(stagedTemp, destination, metadata, entryCount, protoBuf, limits)
            } catch (e: Throwable) {
                discardOnFailure(temp, destination)
                throw e
            }
        }

        /**
         * Stages a library sync upload the way [eu.kanade.tachiyomi.data.sync.SyncManager] builds it,
         * without materializing the entries: the [entries] flow is collected one entry at a time.
         *
         * Order of operations, matching the in-memory path: with [coalesceHitomi], Hitomi entries
         * are coalesced across the whole stream with [coalesceHitomiBackupMangas] semantics — only
         * duplicate identities are buffered, and each merged entry keeps the first occurrence's
         * position — BEFORE [since] filtering; a kept entry's chapters are pruned to
         * `lastModifiedAt >= since`; [metadataFor] then receives the source ids of the final kept
         * entries and their count, and entries plus its result are written atomically to
         * [destination]. Decoded entries are owned by this layer and may be mutated.
         */
        suspend fun stageLocal(
            destination: File,
            protoBuf: ProtoBuf,
            entries: Flow<BackupManga>,
            since: Long?,
            coalesceHitomi: Boolean,
            completeChapterList: Boolean = false,
            limits: BackupLimits = BackupLimits(),
            metadataFor: suspend (sourceIds: Set<Long>, entryCount: Int) -> Backup,
        ): StagedBackup {
            var temp: File? = null
            try {
                val parent = destination.absoluteFile.parentFile
                    ?: throw IOException("Destination has no parent directory: $destination")
                parent.mkdirs()
                val stagedTemp = File.createTempFile(destination.name, ".tmp", parent)
                temp = stagedTemp
                val metadata: Backup
                val entryCount: Int
                if (!coalesceHitomi) {
                    // No coalescing: the entries stream straight into the staged file, delta
                    // filtered in place.
                    val sourceIds = mutableSetOf<Long>()
                    var total = 0L
                    var count = 0
                    stagedTemp.sink().buffer().use { sink ->
                        val writer = BackupWriter(sink, protoBuf)
                        entries.collect { entry ->
                            val kept = if (since != null) filterSince(entry, since) else entry
                            if (kept != null) {
                                total += writeLimitedEntry(writer, protoBuf, kept, limits)
                                sourceIds += kept.source
                                count++
                            }
                        }
                        val meta = metadataFor(sourceIds, count)
                        val metaBytes = encodeMetadata(meta, protoBuf, limits)
                        checkTotalBytes(total + metaBytes.size, limits)
                        sink.write(metaBytes)
                        metadata = meta
                    }
                    entryCount = count
                } else {
                    // Coalescing needs the whole stream, so spill the entries to a scratch file
                    // first (bounded memory) and coalesce from there.
                    val scratch = File.createTempFile(destination.name, ".scratch", parent)
                    try {
                        spill(scratch, protoBuf, entries, limits)
                        val duplicateIdentities = scanDuplicateIdentities(scratch, protoBuf, limits)
                        val merged = mergeDuplicateGroups(
                            scratch,
                            protoBuf,
                            duplicateIdentities,
                            completeChapterList,
                            limits,
                        )
                        val sourceIds = mutableSetOf<Long>()
                        var total = 0L
                        var count = 0
                        stagedTemp.sink().buffer().use { sink ->
                            val writer = BackupWriter(sink, protoBuf)
                            mapReaderExceptions {
                                scratch.source().buffer().use { source ->
                                    val reader = BackupReader(
                                        source,
                                        protoBuf,
                                        limits.maxEntryBytes,
                                        limits.maxMetadataBytes,
                                    )
                                    val seenIdentities = HashSet<Pair<Long, String>>()
                                    while (reader.nextEntry()) {
                                        var entry = reader.readEntry()
                                        if (HitomiIdentity.isHitomiSourceId(entry.source)) {
                                            val identity = HitomiIdentity.normalizeIdentity(entry.source, entry.url)
                                            if (identity in duplicateIdentities) {
                                                // The merged entry takes the first occurrence's slot and
                                                // later duplicates of the identity are skipped.
                                                if (!seenIdentities.add(identity)) continue
                                                entry = merged.getValue(identity)
                                            } else {
                                                // Unique identity: canonicalize via the singleton fast path.
                                                entry = canonicalizeHitomiBackupManga(entry)
                                            }
                                        }
                                        val kept = if (since != null) filterSince(entry, since) else entry
                                        if (kept == null) continue
                                        total += writeLimitedEntry(writer, protoBuf, kept, limits)
                                        sourceIds += kept.source
                                        count++
                                    }
                                }
                            }
                            val meta = metadataFor(sourceIds, count)
                            val metaBytes = encodeMetadata(meta, protoBuf, limits)
                            checkTotalBytes(total + metaBytes.size, limits)
                            sink.write(metaBytes)
                            metadata = meta
                        }
                        entryCount = count
                    } finally {
                        scratch.delete()
                    }
                }
                return promote(stagedTemp, destination, metadata, entryCount, protoBuf, limits)
            } catch (e: Throwable) {
                discardOnFailure(temp, destination)
                throw e
            }
        }

        /** Writes the flow's entries, unfiltered and uncoalesced, to a scratch file. */
        private suspend fun spill(
            file: File,
            protoBuf: ProtoBuf,
            entries: Flow<BackupManga>,
            limits: BackupLimits,
        ) {
            var total = 0L
            file.sink().buffer().use { sink ->
                val writer = BackupWriter(sink, protoBuf)
                entries.collect { entry ->
                    total += writeLimitedEntry(writer, protoBuf, entry, limits)
                    // Enforce the total cap while spilling, not only after the merge passes.
                    checkTotalBytes(total, limits)
                }
            }
        }

        /**
         * Buffers only the entries whose identity is in [duplicateIdentities], across the whole
         * file, and merges each group with [coalesceHitomiBackupMangas]. Returns the merged entry
         * per identity in first-occurrence order; non-duplicate entries are never held.
         */
        private fun mergeDuplicateGroups(
            file: File,
            protoBuf: ProtoBuf,
            duplicateIdentities: Set<Pair<Long, String>>,
            completeChapterList: Boolean,
            limits: BackupLimits,
        ): Map<Pair<Long, String>, BackupManga> {
            val groups = LinkedHashMap<Pair<Long, String>, MutableList<BackupManga>>()
            mapReaderExceptions {
                file.source().buffer().use { source ->
                    val reader = BackupReader(source, protoBuf, limits.maxEntryBytes, limits.maxMetadataBytes)
                    while (reader.nextEntry()) {
                        val entry = reader.readEntry()
                        if (HitomiIdentity.isHitomiSourceId(entry.source)) {
                            val identity = HitomiIdentity.normalizeIdentity(entry.source, entry.url)
                            if (identity in duplicateIdentities) {
                                bufferInto(groups, identity, entry, limits)
                            }
                        }
                    }
                }
            }
            val merged = LinkedHashMap<Pair<Long, String>, BackupManga>()
            for ((identity, group) in groups) {
                merged[identity] = coalesceHitomiBackupMangas(group, completeChapterList).single()
            }
            return merged
        }

        /** The Hitomi identities an earlier entry already claimed, like countHitomiDuplicateIdentities. */
        private fun scanDuplicateIdentities(
            file: File,
            protoBuf: ProtoBuf,
            limits: BackupLimits,
        ): Set<Pair<Long, String>> {
            val seen = HashSet<Pair<Long, String>>()
            val duplicates = HashSet<Pair<Long, String>>()
            mapReaderExceptions {
                file.source().buffer().use { source ->
                    val reader = BackupReader(source, protoBuf, limits.maxEntryBytes, limits.maxMetadataBytes)
                    while (reader.nextEntry()) {
                        val identity = reader.readEntry(EntryIdentity.serializer())
                        if (HitomiIdentity.isHitomiSourceId(identity.source)) {
                            val normalized = HitomiIdentity.normalizeIdentity(identity.source, identity.url)
                            if (!seen.add(normalized)) duplicates += normalized
                        }
                    }
                }
            }
            return duplicates
        }

        private fun bufferInto(
            groups: LinkedHashMap<Pair<Long, String>, MutableList<BackupManga>>,
            identity: Pair<Long, String>,
            entry: BackupManga,
            limits: BackupLimits,
        ) {
            val group = groups.getOrPut(identity) { mutableListOf() }
            if (group.size >= limits.maxDuplicateGroupEntries) {
                throw SyncLimitExceededException(
                    "Hitomi duplicate group exceeds ${limits.maxDuplicateGroupEntries} entries",
                )
            }
            group += entry
        }

        /**
         * Keeps an entry when it changed at or after [since] and prunes its chapters to the same
         * window, mutating the decoded entry in place (the staged layer owns it). Returns null when
         * the entry is dropped. Mirrors the sync delta's changedSince filter.
         */
        private fun filterSince(entry: BackupManga, since: Long): BackupManga? {
            if (entry.lastModifiedAt < since && entry.chapters.none { it.lastModifiedAt >= since }) {
                return null
            }
            entry.chapters = entry.chapters.filter { it.lastModifiedAt >= since }
            return entry
        }

        /** Scans a staged file for its metadata and entry count without decoding the entries. */
        private fun scan(file: File, protoBuf: ProtoBuf, limits: BackupLimits): Pair<Backup, Int> {
            if (file.length() > limits.maxTotalBytes) {
                throw SyncLimitExceededException("Staged backup exceeds ${limits.maxTotalBytes} bytes")
            }
            return mapReaderExceptions {
                file.source().buffer().use { source ->
                    val reader = BackupReader(source, protoBuf, limits.maxEntryBytes, limits.maxMetadataBytes)
                    var count = 0
                    while (reader.nextEntry()) {
                        reader.skipEntry()
                        count++
                    }
                    reader.readMetadata() to count
                }
            }
        }

        private fun writeLimitedEntry(
            writer: BackupWriter,
            protoBuf: ProtoBuf,
            entry: BackupManga,
            limits: BackupLimits,
        ): Long {
            val bytes = protoBuf.encodeToByteArray(BackupManga.serializer(), entry)
            if (bytes.size > limits.maxEntryBytes) {
                throw SyncLimitExceededException("Entry exceeds ${limits.maxEntryBytes} bytes")
            }
            writer.writeEncodedEntry(bytes)
            return bytes.size.toLong()
        }

        private fun encodeMetadata(metadata: Backup, protoBuf: ProtoBuf, limits: BackupLimits): ByteArray {
            val bytes = protoBuf.encodeToByteArray(Backup.serializer(), metadata)
            if (bytes.size > limits.maxMetadataBytes) {
                throw SyncLimitExceededException("Metadata exceeds ${limits.maxMetadataBytes} bytes")
            }
            return bytes
        }

        private fun checkTotalBytes(total: Long, limits: BackupLimits) {
            if (total > limits.maxTotalBytes) {
                throw SyncLimitExceededException("Staged backup exceeds ${limits.maxTotalBytes} bytes")
            }
        }

        /**
         * Moves a fully written temp file onto [destination] and wraps it as an owned staged
         * backup. Callers wrap this in their failure guard, which removes the temp file and a
         * pre-created empty destination when the rename fails.
         */
        private fun promote(
            temp: File,
            destination: File,
            metadata: Backup,
            entryCount: Int,
            protoBuf: ProtoBuf,
            limits: BackupLimits,
        ): StagedBackup {
            if (!temp.renameTo(destination)) {
                temp.delete()
                throw IOException("Failed to stage backup at $destination")
            }
            return StagedBackup(destination, metadata, entryCount, protoBuf, limits, owned = true)
        }

        /** Chunk size for streaming a wire file into the staged temp file. */
        private const val WIRE_COPY_CHUNK_BYTES = 64L * 1024

        /**
         * Streams [source] into [sink] in chunks, classifying only read-side failures: with
         * [isGzip], an [IOException] raised while reading the gzip payload becomes an
         * [InvalidStagedBackupException] (a corrupt payload); limit failures
         * ([SyncLimitExceededException]) and plain-path read failures propagate unchanged. Each
         * chunk is written outside that guard, so a sink write or temp-file I/O failure propagates
         * as its own [IOException] instead of being blamed on the payload.
         */
        internal fun copyExpandedWire(source: BufferedSource, sink: BufferedSink, isGzip: Boolean) {
            val chunk = Buffer()
            while (true) {
                val read = try {
                    source.read(chunk, WIRE_COPY_CHUNK_BYTES)
                } catch (e: IOException) {
                    if (e is SyncLimitExceededException) throw e
                    if (isGzip) throw InvalidStagedBackupException("Corrupt gzip wire file: ${e.message}", e)
                    throw e
                }
                if (read == -1L) break
                if (read > 0) {
                    // Outside the read guard: a write-side failure must not be classified as a
                    // corrupt payload.
                    sink.write(chunk, chunk.size)
                }
            }
        }

        /** A [Source] that throws once more than [maxBytes] have been read through it. */
        private class CountingSource(
            private val delegate: Source,
            private val maxBytes: Long,
            private val description: String,
        ) : Source {
            private var total = 0L

            override fun read(sink: Buffer, byteCount: Long): Long {
                val count = delegate.read(sink, byteCount)
                if (count > 0) {
                    total += count
                    if (total > maxBytes) {
                        throw SyncLimitExceededException("$description exceeds $maxBytes bytes")
                    }
                }
                return count
            }

            override fun timeout(): Timeout = delegate.timeout()

            override fun close() {
                delegate.close()
            }
        }
    }
}

/**
 * Failure cleanup shared by every staging/copy entry point. Deletes the partial temp file and,
 * when the destination exists but is empty (a caller pre-created placeholder that this operation
 * was meant to fill), deletes it too so a failed staging leaves nothing behind. A non-empty
 * destination holds data this operation did not write and is never touched. Catches [Throwable]
 * at the call sites so an [OutOfMemoryError] cannot leave the temp or placeholder behind.
 */
private fun discardOnFailure(temp: File?, destination: File) {
    temp?.delete()
    if (destination.exists() && destination.length() == 0L) {
        destination.delete()
    }
}

/**
 * Maps [BackupReader] failures onto this layer's exceptions: a cap becomes a
 * [SyncLimitExceededException] and a malformed or truncated stream an [InvalidStagedBackupException].
 * Both remain [IOException]s; every other throwable (disk failures included) propagates unchanged.
 */
private inline fun <T> mapReaderExceptions(block: () -> T): T =
    try {
        block()
    } catch (e: BackupReaderLimitException) {
        throw SyncLimitExceededException(e.message ?: "Staged backup exceeds a configured limit", e)
    } catch (e: InvalidBackupStreamException) {
        throw InvalidStagedBackupException(e.message ?: "Invalid backup stream", e)
    }
