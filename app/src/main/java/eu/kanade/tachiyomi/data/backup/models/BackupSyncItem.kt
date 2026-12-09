package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * KUN -->
 * A client-defined sync item: what this client wrote into the server's item store, with the version
 * the server holds and the time it was last changed here.
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1723). The envelope field lives in the fork's
 * `10000-10999` block (see AGENTS.md "Backup protobuf field numbers"); the nested numbers are
 * upstream's, since they only ever travel inside this message.
 */
@Serializable
class BackupSyncItem(
    @ProtoNumber(1) val kind: String = "",
    @ProtoNumber(2) val key: String = "",
    @ProtoNumber(3) val version: Long = 0,
    @ProtoNumber(4) val modifiedAt: Long = 0,
    @ProtoNumber(5) val payload: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?): Boolean =
        other is BackupSyncItem &&
            kind == other.kind &&
            key == other.key &&
            version == other.version &&
            modifiedAt == other.modifiedAt &&
            payload.contentEquals(other.payload)

    override fun hashCode(): Int = listOf(kind, key, version, modifiedAt, payload.contentHashCode()).hashCode()

    override fun toString(): String = "BackupSyncItem(kind=$kind, key=$key, version=$version, modifiedAt=$modifiedAt)"
}
