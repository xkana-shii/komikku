package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

@Serializable
data class Backup(
    // SY -->
    @EncodeDefault
    @ProtoNumber(1) val backupManga: List<BackupManga> = emptyList(),
    // SY <--
    @ProtoNumber(2) var backupCategories: List<BackupCategory> = emptyList(),
    // @ProtoNumber(100) var backupBrokenSources, legacy source model with non-compliant proto number,
    @ProtoNumber(101) var backupSources: List<BackupSource> = emptyList(),
    @ProtoNumber(104) var backupPreferences: List<BackupPreference> = emptyList(),
    @ProtoNumber(105) var backupSourcePreferences: List<BackupSourcePreferences> = emptyList(),
    @ProtoNumber(106) var backupExtensionStores: List<BackupExtensionStore> = emptyList(),
    // SY specific values
    @ProtoNumber(600) var backupSavedSearches: List<BackupSavedSearch> = emptyList(),
    // KMK -->
    // Global Popular/Latest feeds
    @ProtoNumber(610) var backupFeeds: List<BackupFeed> = emptyList(),
    // KMK <--
    // KUN -->
    // SY's source categories ride the backup as one versioned unit (name, order, source set).
    // The number is upstream TachiyomiSY's, not a komi-kun allocation: a SyncYomi server implements
    // SY's schema, so the legacy (non-items) answer must travel at `602` or it is invisible to the
    // server. Upstream numbers win over the fork block (AGENTS.md "Backup protobuf field numbers").
    @EncodeDefault
    @ProtoNumber(602) var backupSourceCategories: List<BackupSourceCategory> = emptyList(),
    // Explicit tombstones a SyncYomi v2 delta carries. `11000` is SyncYomi's own root-envelope
    // band, outside komi-kun's `10000-10999` fork block; see AGENTS.md "Backup protobuf field
    // numbers". A server that predates the field sends none, and the full-snapshot heuristic
    // remains the fallback for it.
    @ProtoNumber(11000) var deletions: List<BackupDeletedItem> = emptyList(),
    /**
     * The client-defined sync items a server that lists the `items` capability stores. Ported from
     * TachiyomiSY (jobobby04/TachiyomiSY#1723) at upstream SY's number `11001` (`deletions` is
     * `11000`): the same reason as `backupSourceCategories` above — a SyncYomi server decodes the
     * items from that tag, so a fork number would hide every item from it. `11001` sits inside
     * SyncYomi's own `11000-11099` root-envelope band, outside komi-kun's `10000-10999` block.
     */
    @ProtoNumber(11001) var syncItems: List<BackupSyncItem> = emptyList(),
    // KUN <--
)
