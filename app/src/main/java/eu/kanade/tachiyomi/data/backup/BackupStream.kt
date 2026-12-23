package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import java.io.EOFException
import java.io.IOException

// KUN -->
/** Thrown by [BackupReader] when an entry or the metadata exceeds one of its configured caps. */
class BackupReaderLimitException(message: String) : IOException(message)

/** Thrown by [BackupReader] when the input is not a well-formed backup stream. */
class InvalidBackupStreamException(message: String, cause: Throwable? = null) : IOException(message, cause)
// KUN <--

/**
 * Writes the same bytes as encoding a whole [Backup], without holding all of its entries at once.
 */
class BackupWriter(
    private val sink: BufferedSink,
    private val parser: ProtoBuf,
) {
    var isEmpty = true
        private set

    fun writeEntry(entry: BackupManga) {
        // KUN -->
        // Encode once here; the framing lives in writeEncodedEntry so callers that already encoded
        // the entry for a size check don't encode it a second time.
        writeEncodedEntry(parser.encodeToByteArray(BackupManga.serializer(), entry))
        // KUN <--
        isEmpty = false
    }

    // KUN -->
    /**
     * Writes an already-encoded [BackupManga] entry with the same framing as [writeEntry], so
     * callers enforcing per-entry size limits can check the encoded size without encoding twice.
     */
    internal fun writeEncodedEntry(bytes: ByteArray) {
        sink.writeVarint(ENTRY_TAG)
        sink.writeVarint(bytes.size.toLong())
        sink.write(bytes)
        isEmpty = false
    }
    // KUN <--

    /**
     * Writes the other fields after the entries, as [metadata] without entries of its own.
     */
    fun writeMetadata(metadata: Backup) {
        val bytes = parser.encodeToByteArray(Backup.serializer(), metadata)
        sink.write(bytes)
        if (bytes.isNotEmpty()) isEmpty = false
    }
}

// KUN -->
/**
 * Reads an encoded [Backup] one entry at a time. Every other field is set aside for [readMetadata], wherever it
 * appears.
 *
 * Malformed or truncated input throws an [InvalidBackupStreamException] and exceeding a cap throws a
 * [BackupReaderLimitException]; both are [IOException]s, so callers catching [IOException] keep working.
 */
// KUN <--
class BackupReader(
    private val source: BufferedSource,
    private val parser: ProtoBuf,
    // KUN -->
    // Caps that keep a malformed or hostile file from forcing unbounded allocation while reading.
    // The defaults (unlimited) preserve the previous behavior for existing callers.
    private val maxEntryBytes: Long = Long.MAX_VALUE,
    private val maxMetadataBytes: Long = Long.MAX_VALUE,
    // KUN <--
) {
    private val metadata = Buffer()
    private var entryLength = NO_ENTRY

    // KUN -->
    /** Turns a premature end of input into the invalid-stream exception instead of a bare [EOFException]. */
    private inline fun <T> truncatedGuard(block: () -> T): T =
        try {
            block()
        } catch (e: EOFException) {
            throw InvalidBackupStreamException("Truncated backup stream", e)
        }
    // KUN <--

    /**
     * Moves to the next entry, which [readEntry] or [skipEntry] then consumes.
     *
     * @return false once the input is exhausted.
     */
    fun nextEntry(): Boolean {
        check(entryLength == NO_ENTRY)
        // KUN -->
        return truncatedGuard {
            while (!source.exhausted()) {
                val tag = source.readVarint()
                val fieldNumber = tag ushr 3
                val wireType = (tag and 0x7).toInt()
                if (fieldNumber == 0L) throw InvalidBackupStreamException("Invalid field number 0")

                if (tag == ENTRY_TAG) {
                    entryLength = source.readLength()
                    return true
                }

                metadata.writeVarint(tag)
                when (wireType) {
                    WIRE_TYPE_VARINT -> metadata.writeVarint(source.readVarint())
                    WIRE_TYPE_FIXED64 -> metadata.write(source, 8)
                    WIRE_TYPE_LENGTH_DELIMITED -> {
                        val length = source.readLength()
                        // KUN -->
                        // Reject before reading the payload into the in-memory metadata buffer.
                        if (length > maxMetadataBytes - metadata.size) {
                            throw BackupReaderLimitException("Metadata exceeds $maxMetadataBytes bytes")
                        }
                        // KUN <--
                        metadata.writeVarint(length)
                        metadata.write(source, length)
                    }
                    WIRE_TYPE_FIXED32 -> metadata.write(source, 4)
                    else -> throw InvalidBackupStreamException("Unsupported wire type $wireType")
                }
                // KUN -->
                if (metadata.size > maxMetadataBytes) throw BackupReaderLimitException("Metadata exceeds $maxMetadataBytes bytes")
                // KUN <--
            }
            false
        }
        // KUN <--
    }

    fun readEntry(): BackupManga = readEntry(BackupManga.serializer())

    /**
     * Decodes the entry as [deserializer], which can declare only the fields it needs so the rest are skipped.
     */
    fun <T> readEntry(deserializer: DeserializationStrategy<T>): T =
        // KUN -->
        truncatedGuard {
            val bytes = source.readByteArray(takeEntryLength())
            decode(deserializer, bytes)
        }
    // KUN <--

    fun skipEntry() {
        // KUN -->
        truncatedGuard {
            source.skip(takeEntryLength())
        }
        // KUN <--
    }

    /**
     * Skips the remaining entries and decodes everything else as a [Backup] without entries.
     */
    fun readMetadata(): Backup =
        // KUN -->
        truncatedGuard {
            if (entryLength != NO_ENTRY) skipEntry()
            while (nextEntry()) skipEntry()
            decode(Backup.serializer(), metadata.readByteArray())
        }
    // KUN <--

    private fun takeEntryLength(): Long {
        check(entryLength != NO_ENTRY)
        // KUN -->
        if (entryLength > maxEntryBytes) throw BackupReaderLimitException("Entry exceeds $maxEntryBytes bytes")
        // KUN <--
        return entryLength.also { entryLength = NO_ENTRY }
    }

    private fun <T> decode(deserializer: DeserializationStrategy<T>, bytes: ByteArray): T {
        return try {
            parser.decodeFromByteArray(deserializer, bytes)
        } catch (e: SerializationException) {
            // KUN -->
            throw InvalidBackupStreamException("Invalid backup stream content", e)
            // KUN <--
        }
    }
}

private fun BufferedSource.readVarint(): Long {
    var result = 0L
    for (shift in 0 until Long.SIZE_BITS step 7) {
        val byte = readByte().toInt()
        result = result or ((byte and 0x7F).toLong() shl shift)
        if ((byte and 0x80) == 0) return result
    }
    // KUN -->
    throw InvalidBackupStreamException("Malformed varint")
    // KUN <--
}

private fun BufferedSource.readLength(): Long {
    val length = readVarint()
    // KUN -->
    if (length !in 0..Int.MAX_VALUE) throw InvalidBackupStreamException("Invalid length $length")
    // KUN <--
    return length
}

private fun BufferedSink.writeVarint(value: Long) {
    var remaining = value
    while ((remaining and 0x7FL.inv()) != 0L) {
        writeByte((remaining and 0x7F).toInt() or 0x80)
        remaining = remaining ushr 7
    }
    writeByte(remaining.toInt())
}

private const val WIRE_TYPE_VARINT = 0
private const val WIRE_TYPE_FIXED64 = 1
private const val WIRE_TYPE_LENGTH_DELIMITED = 2
private const val WIRE_TYPE_FIXED32 = 5

// Backup.backupManga is field 1, and each entry is length-delimited
private const val ENTRY_TAG = 1L shl 3 or WIRE_TYPE_LENGTH_DELIMITED.toLong()

private const val NO_ENTRY = -1L
