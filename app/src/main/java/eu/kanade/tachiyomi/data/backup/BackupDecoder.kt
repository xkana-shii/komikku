package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.net.Uri
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import komikun.hitomi.HitomiIdentity
import komikun.hitomi.HitomiIdentityFingerprint
import komikun.hitomi.hitomiIdentityFingerprint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import okio.BufferedSource
import okio.buffer
import okio.gzip
import okio.source
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import java.io.IOException

@Inject
class BackupDecoder(
    private val context: Context,
    private val parser: ProtoBuf,
) {
    /**
     * Decode everything but the entries of a potentially-gzipped backup, counting the entries without decoding them.
     */
    fun decodeMetadata(uri: Uri): Metadata {
        return read(uri) { reader ->
            orInvalid {
                var entryCount = 0
                while (reader.nextEntry()) {
                    reader.skipEntry()
                    entryCount++
                }
                Metadata(entryCount, reader.readMetadata())
            }
        }
    }

    // KUN -->
    /**
     * Like [decodeMetadata], but also counts the Hitomi entries [coalesceHitomiBackupMangas] will
     * coalesce away (`countHitomiDuplicateIdentities`) and keeps compact fingerprints of the
     * duplicate identities, so a restore can size its progress and buffer only entries that
     * actually have duplicates without materializing the whole library. Each entry is read for
     * only its source and url; every other field is skipped. The scanner retains one 128-bit
     * fingerprint per Hitomi identity, never the entry or its URL.
     */
    fun decodeRestoreMetadata(uri: Uri): Metadata {
        return read(uri) { reader ->
            orInvalid {
                var entryCount = 0
                var hitomiDuplicates = 0
                val seen = HashSet<HitomiIdentityFingerprint>()
                val duplicateFingerprints = HashSet<HitomiIdentityFingerprint>()
                while (reader.nextEntry()) {
                    val identity = reader.readEntry(EntryIdentity.serializer())
                    if (HitomiIdentity.isHitomiSourceId(identity.source)) {
                        val fingerprint = hitomiIdentityFingerprint(identity.source, identity.url)
                        if (!seen.add(fingerprint)) {
                            hitomiDuplicates++
                            duplicateFingerprints += fingerprint
                        }
                    }
                    entryCount++
                }
                Metadata(
                    entryCount = entryCount,
                    backup = reader.readMetadata(),
                    hitomiDuplicates = hitomiDuplicates,
                    hitomiDuplicateFingerprints = duplicateFingerprints,
                )
            }
        }
    }

    /** The fields a restore progress count needs from one entry: its Hitomi identity only. */
    @Serializable
    private class EntryIdentity(
        @ProtoNumber(1) val source: Long = 0,
        @ProtoNumber(2) val url: String = "",
    )
    // KUN <--

    /**
     * Like [decodeMetadata], but hands each entry to [onEntry] decoded as [entry], which can declare only the fields
     * it needs so the rest are skipped.
     */
    fun <T> decodeMetadata(uri: Uri, entry: DeserializationStrategy<T>, onEntry: (T) -> Unit): Metadata {
        return read(uri) { reader ->
            var entryCount = 0
            while (orInvalid { reader.nextEntry() }) {
                onEntry(orInvalid { reader.readEntry(entry) })
                entryCount++
            }
            Metadata(entryCount, orInvalid { reader.readMetadata() })
        }
    }

    // KUN -->
    /**
     * Decode the entries of a potentially-gzipped backup one at a time, skipping those whose index [include] rejects.
     *
     * The fork restores in several passes (new entries, then existing ones, then deferred merge entries), so reading
     * has to be able to skip the entries a previous pass already took; upstream decodes every entry exactly once
     * since Mihon 3ed83a8d32.
     */
    fun decodeEntries(uri: Uri, include: (index: Int) -> Boolean = { true }): Flow<BackupManga> = flow {
        read(uri) { reader ->
            var index = 0
            while (orInvalid { reader.nextEntry() }) {
                if (include(index++)) {
                    emit(orInvalid { reader.readEntry() })
                } else {
                    orInvalid { reader.skipEntry() }
                }
            }
        }
    }
    // KUN <--

    private inline fun <T> read(uri: Uri, block: (BackupReader) -> T): T {
        return context.contentResolver.openInputStream(uri)!!.use { inputStream ->
            val source = inputStream.source().buffer()

            val peeked = source.peek().apply {
                require(2)
            }
            val id1id2 = peeked.readShort()
            val backupSource: BufferedSource = when (id1id2.toInt()) {
                0x1f8b -> source.gzip().buffer() // 0x1f8b is gzip magic bytes
                MAGIC_JSON_SIGNATURE1, MAGIC_JSON_SIGNATURE2, MAGIC_JSON_SIGNATURE3 -> {
                    throw IOException(context.stringResource(MR.strings.invalid_backup_file_json))
                }
                else -> source
            }

            backupSource.use { block(BackupReader(it, parser)) }
        }
    }

    // Only around reading, so the JSON error above and anything thrown downstream of emit keep their own messages
    private inline fun <T> orInvalid(block: () -> T): T {
        return try {
            block()
        } catch (e: IOException) {
            throw IOException(context.stringResource(MR.strings.invalid_backup_file_unknown), e)
        }
    }

    data class Metadata(
        val entryCount: Int,
        val backup: Backup,
        // KUN -->
        /**
         * How many Hitomi entries duplicate another entry's normalized identity and are coalesced
         * away before chunking; 0 for the plain [BackupDecoder.decodeMetadata] count.
         */
        val hitomiDuplicates: Int = 0,
        /**
         * Compact 128-bit fingerprints (see [komikun.hitomi.hitomiIdentityFingerprint]) of the
         * Hitomi identities that have more than one entry; only those identities need to be
         * buffered for cross-chunk coalescing.
         */
        val hitomiDuplicateFingerprints: Set<HitomiIdentityFingerprint> = emptySet(),
        // KUN <--
    )

    companion object {
        private const val MAGIC_JSON_SIGNATURE1 = 0x7b7d // `{}`
        private const val MAGIC_JSON_SIGNATURE2 = 0x7b22 // `{"`
        private const val MAGIC_JSON_SIGNATURE3 = 0x7b0a // `{\n`
    }
}
