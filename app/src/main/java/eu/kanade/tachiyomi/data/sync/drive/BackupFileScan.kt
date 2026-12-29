// KNS -->
package eu.kanade.tachiyomi.data.sync.drive

import komikun.sync.InvalidStagedBackupException
import okio.BufferedSource
import okio.buffer
import okio.source
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile

private const val ENTRY_FIELD = 1

/**
 * Reads an already staged (and so already size-checked) backup file field by field. [onEntry] gets each manga with
 * its position in the file, [onField] every other field of the root message as it was written, tag included.
 */
internal fun scanBackupFile(
    file: File,
    onEntry: (bytes: ByteArray, offset: Long) -> Unit,
    onField: (number: Int, raw: ByteArray) -> Unit = { _, _ -> },
) {
    try {
        file.source().buffer().use { source ->
            var position = 0L
            while (!source.exhausted()) {
                val header = java.io.ByteArrayOutputStream()
                val tag = source.varint(header)
                val number = (tag ushr 3).toInt()
                val bodySize = when ((tag and 7).toInt()) {
                    WIRE_VARINT -> {
                        source.varint(header)
                        0L
                    }
                    WIRE_FIXED64 -> 8L
                    WIRE_FIXED32 -> 4L
                    WIRE_BYTES -> source.varint(header)
                    else -> throw InvalidStagedBackupException("Unsupported wire type in $file")
                }
                if (bodySize < 0 || bodySize > Int.MAX_VALUE) throw InvalidStagedBackupException("Invalid field length")
                val body = source.readByteArray(bodySize)
                val offset = position + header.size()
                if (number == ENTRY_FIELD) {
                    onEntry(body, offset)
                } else {
                    header.write(body, 0, body.size)
                    onField(number, header.toByteArray())
                }
                position = offset + bodySize
            }
        }
    } catch (e: EOFException) {
        throw InvalidStagedBackupException("Truncated backup file", e)
    }
}

private fun BufferedSource.varint(copy: java.io.ByteArrayOutputStream): Long {
    var shift = 0
    var value = 0L
    while (true) {
        if (shift > 63) throw InvalidStagedBackupException("Invalid varint")
        val byte = readByte().toInt()
        copy.write(byte)
        value = value or ((byte and 0x7f).toLong() shl shift)
        if (byte and 0x80 == 0) return value
        shift += 7
    }
}

/** Where each entry of a staged file is, so one can be read without the others. */
internal class EntryOffsets private constructor(
    private val file: File,
    private val positions: LinkedHashMap<String, Pair<Long, Int>>,
) {
    val keys: Set<String> get() = positions.keys

    fun open(): Reader = Reader(RandomAccessFile(file, "r"))

    inner class Reader(private val access: RandomAccessFile) : java.io.Closeable {
        fun read(key: String): ByteArray? {
            val (offset, size) = positions[key] ?: return null
            val bytes = ByteArray(size)
            access.seek(offset)
            access.readFully(bytes)
            return bytes
        }

        override fun close() = access.close()
    }

    companion object {
        fun of(file: File): EntryOffsets {
            val positions = LinkedHashMap<String, Pair<Long, Int>>()
            scanBackupFile(file, { bytes, offset -> positions[entryKey(RawMessage(bytes))] = offset to bytes.size })
            return EntryOffsets(file, positions)
        }
    }
}
// KNS <--
