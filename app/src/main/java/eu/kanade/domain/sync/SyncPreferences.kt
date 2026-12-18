package eu.kanade.domain.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.sync.ItemId
import eu.kanade.tachiyomi.data.sync.PendingMangaDeletion
import eu.kanade.tachiyomi.data.sync.PendingSourceCategoryDeletion
import eu.kanade.tachiyomi.data.sync.SettingsRecord
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncedItem
import eu.kanade.tachiyomi.data.sync.canonicalChapterKey
import eu.kanade.tachiyomi.data.sync.decodeSyncedItems
import eu.kanade.tachiyomi.data.sync.decodeSyncedSettings
import eu.kanade.tachiyomi.data.sync.encodeEntries
import eu.kanade.tachiyomi.data.sync.encodeSettingEntries
import eu.kanade.tachiyomi.data.sync.mangaKeyOf
import eu.kanade.tachiyomi.data.sync.mangaTombstoneKey
import eu.kanade.tachiyomi.data.sync.models.SyncTriggerOptions
import eu.kanade.tachiyomi.data.sync.parsePendingMangaDeletion
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.history.service.HistoryTombstoneDeliverability
import java.util.UUID
import kotlin.time.Clock

@Inject
@SingleIn(AppScope::class)
class SyncPreferences(
    private val preferenceStore: PreferenceStore,
) {
    val clientHost = preferenceStore.getString("connection_sync_client_host", "https://sync.tachiyomi.org")
    val clientAPIKey = preferenceStore.getString("connection_sync_client_api_key", "")

    // KUN -->
    /**
     * Extra headers for a proxy in front of the sync server, such as a Cloudflare Access service
     * token. App-state keys, so the credentials never land in a backup or a sync.
     *
     * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1711).
     */
    val clientExtraHeadersEnabled = preferenceStore.getBoolean(
        Preference.appStateKey("sync_client_extra_headers_enabled"),
        false,
    )
    val clientExtraHeaders = preferenceStore.getString(
        Preference.appStateKey("sync_client_extra_headers"),
        "",
    )
    // KUN <--

    val lastSyncTimestamp = preferenceStore.getLong(Preference.appStateKey("last_sync_timestamp"), 0L)

    val lastSyncEtag = preferenceStore.getString(Preference.appStateKey("sync_etag"), "")

    // SY -->
    // SyncYomi protocol v2 state
    val syncCursor = preferenceStore.getLong(Preference.appStateKey("sync_cursor"), 0L)

    /** Epoch seconds of the start of the last successful sync; the next delta starts here. */
    val lastPushedAt = preferenceStore.getLong(Preference.appStateKey("sync_last_pushed_at"), 0L)

    /** Epoch millis of the last sync that carried the complete library. */
    val lastFullSync = preferenceStore.getLong(Preference.appStateKey("sync_last_full_sync"), 0L)
    val fullSyncRequested = preferenceStore.getBoolean(
        Preference.appStateKey("sync_full_requested"),
        false,
    )
    val serverSupportsV2 = preferenceStore.getBoolean(
        Preference.appStateKey("sync_server_supports_v2"),
        false,
    )
    // KUN -->
    /** Whether the probed host lists the client-defined sync items ("items" capability). */
    val serverSupportsItems = preferenceStore.getBoolean(
        Preference.appStateKey("sync_server_supports_items"),
        false,
    )
    // KUN -->
    /** The capability features the probed server listed; unset until a probe on this build stored them. */
    val serverFeatures: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("sync_server_features"),
        emptySet(),
    )
    /** The field kinds the probed server keeps unlisted fields for (empty without `known-fields`). */
    val serverKnownFieldKinds: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("sync_server_known_field_kinds"),
        emptySet(),
    )
    /** When the capability probe last ran; a probe older than a day is refreshed. */
    val v2ProbedAtMillis = preferenceStore.getLong(Preference.appStateKey("sync_v2_probed_at"), 0L)
    // KUN <--
    val v2ProbedHost = preferenceStore.getString(Preference.appStateKey("sync_v2_probed_host"), "")
    val pendingDeletedCategoryUids = preferenceStore.getStringSet(
        Preference.appStateKey("sync_pending_deleted_category_uids"),
        emptySet(),
    )
    // KUN -->
    /** Deleted source categories queued for a SyncYomi tombstone; entries are `uid` or `uid|atSeconds`. */
    val pendingDeletedSourceCategoryUids = preferenceStore.getStringSet(
        Preference.appStateKey("sync_pending_deleted_source_category_uids"),
        emptySet(),
    )
    // KUN <--
    // KUN -->
    /** Chapter keys a source dropped, kept until the server acknowledges the tombstone. */
    val pendingDeletedChapterKeys = preferenceStore.getStringSet(
        Preference.appStateKey("sync_pending_deleted_chapter_keys"),
        emptySet(),
    )
    /**
     * Manga keys a local hard delete removed, kept until the server acknowledges the tombstone.
     *
     * Each entry is a [PendingMangaDeletion] encoding, not a bare key: an entry queued by an older
     * build is still a bare key and still decodes (untimed), so upgrading loses no queued deletion.
     */
    val pendingDeletedMangaKeys = preferenceStore.getStringSet(
        Preference.appStateKey("sync_pending_deleted_manga_keys"),
        emptySet(),
    )

    // The history tombstones are not kept here: they are rows of `pending_history_deletion`, so
    // "clear all history" queues one row per entry instead of one preference key per entry. See
    // HistoryRepository.getPendingHistoryDeletions.
    // KUN <--
    // SY <--

    // KUN -->
    /**
     * A force push whose server upload was accepted but whose local half (database bump and restore)
     * has not necessarily finished. A later run that still uses SyncYomi resumes the repair instead
     * of uploading the raised versions as an ordinary delta with empty disabled sections.
     */
    val forcePushPending = preferenceStore.getBoolean(
        Preference.appStateKey("sync_force_push_pending"),
        false,
    )

    /**
     * Whether the pinned-source set is synced. Off by default: pinned sources are usually
     * device-specific, so the key is excluded from the sync upload and skipped on restore.
     * When on, the synced set replaces the local pins.
     *
     * App-state key: this is a per-device choice and must not be uploaded or restored with app
     * settings, or enabling it on one device would silently enable it on all of them.
     */
    val syncPinnedSources = preferenceStore.getBoolean(
        Preference.appStateKey("sync_pinned_sources"),
        false,
    )
    // KUN <--

    val syncInterval = preferenceStore.getInt("sync_interval", 0)
    val syncService = preferenceStore.getInt("sync_service", 0)

    // KMK -->
    val webDavUrl = preferenceStore.getString("connection_webdav_url", "")
    val webDavUsername = preferenceStore.getString("connection_webdav_username", "")
    val webDavPassword = preferenceStore.getString("connection_webdav_password", "")
    val webDavFolder = preferenceStore.getString("connection_webdav_folder", "komikku")
    // KMK <--

    val googleDriveAccessToken = preferenceStore.getString(
        Preference.appStateKey("connection_google_drive_access_token"),
        "",
    )

    val googleDriveRefreshToken = preferenceStore.getString(
        Preference.appStateKey("connection_google_drive_refresh_token"),
        "",
    )

    fun uniqueDeviceID(): String {
        val uniqueIDPreference = preferenceStore.getString(Preference.appStateKey("unique_device_id"), "")

        // Retrieve the current value of the preference
        var uniqueID = uniqueIDPreference.get()
        if (uniqueID.isBlank()) {
            uniqueID = UUID.randomUUID().toString()
            uniqueIDPreference.set(uniqueID)
        }

        return uniqueID
    }

    fun isSyncEnabled(): Boolean {
        return syncService.get() != SyncManager.SyncService.NONE.value
    }

    // KUN -->
    /**
     * Only the SyncYomi service consumes these tombstones, and only once the server is known to
     * speak protocol v2. Recording them for Google Drive, WebDAV or an old v1 SyncYomi server would
     * let the sets grow without bound and then flush a stale backlog once the user switches to a v2
     * server, potentially deleting live categories or chapters.
     *
     * [serverSupportsV2] is the persisted flag that SyncYomiSyncService sets when the capability
     * probe succeeds; it is only meaningful for the host it was probed against, so require a match.
     *
     * This is the cached probe result, not a live check: the settings UI uses it to decide whether
     * pinned-source replacement can be offered, without probing the server on every screen open.
     */
    fun isSyncYomiV2(): Boolean {
        return syncService.get() == SyncManager.SyncService.SYNCYOMI.value &&
            v2ProbedHost.get() == clientHost.get() &&
            serverSupportsV2.get()
    }

    /**
     * Whether the current SyncYomi host both merges for us and lists the client-defined sync items,
     * so an item written here is stored and echoed back instead of dropped.
     */
    fun syncsItems(): Boolean = mergesOnServer() && serverSupportsItems.get()

    /** Whether the configured server merges an upload for us (SyncYomi protocol v2 on the probed host). */
    fun mergesOnServer(): Boolean = isSyncYomiV2()

    /**
     * The three-state answer behind the removal gate and the stranded-marker sweep: whether a
     * history removal can be queued for a server tombstone at all.
     *
     * Only the SyncYomi service consumes the queue, and only while the history section is enabled;
     * anything else is [HistoryTombstoneDeliverability.UNDELIVERABLE] and no request will ever read
     * the marker. For SyncYomi the answer depends on the capability probe, which is cached per host:
     * a host that answered "no" is undeliverable, but a host that has *not* answered yet is
     * [HistoryTombstoneDeliverability.UNKNOWN], not a refusal. The sync run probes before it decides
     * anything, so the sweep never has to guess.
     */
    fun historyTombstoneDeliverability(): HistoryTombstoneDeliverability {
        if (syncService.get() != SyncManager.SyncService.SYNCYOMI.value) {
            return HistoryTombstoneDeliverability.UNDELIVERABLE
        }
        if (!getSyncSettings().history) return HistoryTombstoneDeliverability.UNDELIVERABLE
        if (v2ProbedHost.get() != clientHost.get()) return HistoryTombstoneDeliverability.UNKNOWN
        return if (serverSupportsV2.get()) {
            HistoryTombstoneDeliverability.DELIVERABLE
        } else {
            HistoryTombstoneDeliverability.UNDELIVERABLE
        }
    }

    /** Serialises the read-modify-write of the tombstone sets so concurrent edits are not lost. */
    private val tombstoneLock = Any()
    // KUN <--

    // SY -->
    /**
     * Remembers a deleted category so the next SyncYomi v2 request can send it as a tombstone.
     */
    fun rememberDeletedCategory(uid: Long) {
        // KUN -->
        if (uid == 0L || !isSyncYomiV2()) return
        synchronized(tombstoneLock) {
            pendingDeletedCategoryUids.set(pendingDeletedCategoryUids.get() + uid.toString())
        }
        // KUN <--
    }

    // KUN -->
    /** Pending source-category deletions, decoded; an entry that cannot be read is left out. */
    internal fun pendingSourceCategoryDeletions(): List<PendingSourceCategoryDeletion> =
        pendingDeletedSourceCategoryUids.get().mapNotNull(PendingSourceCategoryDeletion::decode)

    /** The uids of the pending source-category deletions, whatever time each carries. */
    fun pendingSourceCategoryUids(): Set<String> =
        pendingSourceCategoryDeletions().mapTo(mutableSetOf()) { it.uid.toString() }

    /**
     * Remembers a deleted source category so the next SyncYomi v2 request can send it as a tombstone.
     *
     * [atSeconds] travels with the uid so a peer can tell the deletion from a copy it modified
     * afterwards; one this device does not know is stamped now, which keeps the entry ordered but
     * never lets it silently claim a time before the deletion.
     */
    fun rememberDeletedSourceCategory(uid: Long, atSeconds: Long? = null) {
        if (uid == 0L || !isSyncYomiV2() || !getSyncSettings().sourceCategories) return
        val deletion = PendingSourceCategoryDeletion(uid, atSeconds?.takeIf { it > 0 } ?: Clock.System.now().epochSeconds)
        synchronized(tombstoneLock) {
            val kept = pendingSourceCategoryDeletions().filterNot { it.uid == uid }
            pendingDeletedSourceCategoryUids.set(
                (kept + deletion).mapTo(mutableSetOf(), PendingSourceCategoryDeletion::encode),
            )
        }
    }

    fun forgetDeletedSourceCategories(uids: Collection<String>) {
        val forgotten = uids.toSet()
        synchronized(tombstoneLock) {
            val pending = pendingDeletedSourceCategoryUids.get()
            val remaining = pending
                .filterNot { PendingSourceCategoryDeletion.decode(it)?.uid?.toString() in forgotten }
                .toSet()
            if (remaining.size != pending.size) pendingDeletedSourceCategoryUids.set(remaining)
        }
    }

    /**
     * Forgets category tombstones for categories that are seen live again, so a live category is
     * never deleted on the server.
     */
    fun forgetDeletedCategory(uids: Collection<Long>) {
        if (uids.isEmpty()) return
        val keys = uids.mapTo(mutableSetOf()) { it.toString() }
        synchronized(tombstoneLock) {
            val pending = pendingDeletedCategoryUids.get()
            val remaining = pending - keys
            if (remaining.size != pending.size) pendingDeletedCategoryUids.set(remaining)
        }
    }
    // KUN <--
    // KUN -->
    /**
     * Remembers the chapters a source dropped, so the next SyncYomi v2 request can tombstone them.
     */
    // KUN <--
    fun rememberDeletedChapters(keys: Collection<String>) {
        // KUN -->
        if (keys.isEmpty() || !isSyncYomiV2()) return
        synchronized(tombstoneLock) {
            val incoming = keys.mapTo(mutableSetOf()) { canonicalChapterKey(it) ?: it }
            val pending = pendingDeletedChapterKeys.get()
                .mapTo(mutableSetOf()) { canonicalChapterKey(it) ?: it }
            pendingDeletedChapterKeys.set(pending + incoming)
        }
        // KUN <--
    }

    // KUN -->
    /**
     * The queued chapter tombstones with Hitomi identities normalized. A legacy Hitomi key is
     * rewritten in place, idempotently, so the canonical key the server acknowledges also removes
     * the entry an older build queued. Unreadable and non-Hitomi keys stay untouched.
     */
    internal fun pendingDeletedChapters(): Set<String> {
        synchronized(tombstoneLock) {
            val pending = pendingDeletedChapterKeys.get()
            val normalized = pending.mapTo(mutableSetOf()) { canonicalChapterKey(it) ?: it }
            if (normalized != pending) pendingDeletedChapterKeys.set(normalized)
            return normalized
        }
    }

    /**
     * Rewrites the pending manga and chapter tombstone queues under the tombstone lock, so a
     * concurrent queue edit cannot be lost between the read and the write. Each queue is written
     * back only when its rewrite actually changed it.
     */
    internal fun rewritePendingTombstones(
        manga: (Set<String>) -> Set<String>,
        chapters: (Set<String>) -> Set<String>,
    ) {
        synchronized(tombstoneLock) {
            val currentManga = pendingDeletedMangaKeys.get()
            val rewrittenManga = manga(currentManga)
            if (rewrittenManga != currentManga) pendingDeletedMangaKeys.set(rewrittenManga)
            val currentChapters = pendingDeletedChapterKeys.get()
            val rewrittenChapters = chapters(currentChapters)
            if (rewrittenChapters != currentChapters) pendingDeletedChapterKeys.set(rewrittenChapters)
        }
    }

    /**
     * Forgets chapters a source re-added before they were sent, so a live chapter is never tombstoned.
     */
    // KUN <--
    fun forgetDeletedChapters(keys: Collection<String>) {
        // KUN -->
        synchronized(tombstoneLock) {
            val forgottenRaw = keys.toSet()
            val forgottenCanonical = keys.mapTo(mutableSetOf()) { canonicalChapterKey(it) ?: it }
            val pending = pendingDeletedChapterKeys.get()
            val remaining = pending
                .filterNot { existing ->
                    existing in forgottenRaw ||
                        (canonicalChapterKey(existing) ?: existing) in forgottenCanonical
                }
                .mapTo(mutableSetOf()) { canonicalChapterKey(it) ?: it }
            if (remaining != pending) pendingDeletedChapterKeys.set(remaining)
        }
        // KUN <--
    }

    // KUN -->
    /** The queued manga deletions, decoded; an entry that cannot be read is left out and re-sent never. */
    internal fun pendingMangaDeletions(): List<PendingMangaDeletion> =
        pendingDeletedMangaKeys.get().mapNotNull(::parsePendingMangaDeletion)

    /**
     * Remembers locally hard-deleted manga so the next SyncYomi v2 request can tombstone them.
     *
     * [PendingMangaDeletion.atSeconds] travels with the key so a peer can tell a tombstone from a
     * row it touched again afterwards (see `applyDeletions`); a deletion this device has no time
     * for is still queued, untimed, since dropping it would let the peer keep the manga.
     *
     * A device with library sync disabled does not manage the server's library rows, so it must not
     * record manga tombstones either; they would delete rows it never uploaded.
     */
    internal fun rememberDeletedManga(deletions: Collection<PendingMangaDeletion>) {
        if (deletions.isEmpty() || !isSyncYomiV2() || !getSyncSettings().libraryEntries) return
        // A legacy Hitomi key is rewritten to its canonical form so old and new queued forms match.
        val normalized = deletions.map { deletion ->
            val parsed = mangaKeyOf(deletion.key) ?: return@map deletion
            PendingMangaDeletion(mangaTombstoneKey(parsed.first, parsed.second), deletion.atSeconds)
        }
        val rememberedKeys = normalized.mapTo(mutableSetOf()) { it.key }
        synchronized(tombstoneLock) {
            // A key deleted twice keeps one entry, the newest time this device knows.
            val kept = pendingMangaDeletions().filterNot { it.key in rememberedKeys }
            pendingDeletedMangaKeys.set((kept + normalized).mapTo(mutableSetOf()) { it.encode() })
        }
    }

    // KUN -->
    /** The records of the client-defined sync items this device last synced, as stored entries. */
    private val syncedItemEntries = preferenceStore.getStringSet(
        Preference.appStateKey("sync_synced_items"),
        emptySet(),
    )

    internal fun syncedItems(): Map<ItemId, SyncedItem> = decodeSyncedItems(syncedItemEntries.get())

    internal fun setSyncedItems(items: Map<ItemId, SyncedItem>) = syncedItemEntries.set(items.encodeEntries())

    /** The fingerprints of the settings this device last synced, with the section switches they were made under. */
    private val syncedSettingEntries = preferenceStore.getStringSet(
        Preference.appStateKey("sync_settings_record"),
        emptySet(),
    )
    private val syncedSettingKinds = preferenceStore.getStringSet(
        Preference.appStateKey("sync_settings_record_kinds"),
        emptySet(),
    )
    /** The manga payload parts last synced on this build; null until recorded. */
    private val syncedMangaPartEntries: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("sync_manga_parts_synced"),
        emptySet(),
    )

    /** Null until a sync on this build has recorded them. */
    internal fun syncedMangaParts(): Set<String>? =
        if (syncedMangaPartEntries.isSet()) syncedMangaPartEntries.get() else null

    internal fun setSyncedMangaParts(parts: Set<String>) = syncedMangaPartEntries.set(parts)

    /** Null until a sync has settled, which is different from a record that holds no setting yet. */
    internal fun syncedSettings(): SettingsRecord? {
        if (!syncedSettingEntries.isSet()) return null
        return SettingsRecord(syncedSettingKinds.get(), decodeSyncedSettings(syncedSettingEntries.get()))
    }

    internal fun setSyncedSettings(record: SettingsRecord) {
        syncedSettingKinds.set(record.covers)
        syncedSettingEntries.set(record.fingerprints.encodeSettingEntries())
    }

    /**
     * Forgets every synced item and setting record and asks for a full sync: the records describe a
     * server this device no longer trusts, and only a full answer re-establishes what it holds.
     */
    fun resetSyncedItems() {
        syncedItemEntries.delete()
        syncedSettingEntries.delete()
        syncedSettingKinds.delete()
        fullSyncRequested.set(true)
    }
    // KUN <--

    /**
     * Empties every queued tombstone. Called when the configured sync server changes: a deletion
     * queued for the old server names a row there, and sending it to the new one would delete a
     * manga, chapter or category the user still has.
     */
    fun forgetAllDeletions() {
        synchronized(tombstoneLock) {
            pendingDeletedCategoryUids.set(emptySet())
            pendingDeletedSourceCategoryUids.set(emptySet())
            pendingDeletedChapterKeys.set(emptySet())
            pendingDeletedMangaKeys.set(emptySet())
        }
    }

    /** The server the queued tombstones belong to. */
    fun syncServer(): SyncServer = SyncServer(syncService.get(), clientHost.get(), clientAPIKey.get())

    /** The configured server, emitted again whenever any part of it changes. */
    fun syncServers(): Flow<SyncServer> =
        combine(syncService.changes(), clientHost.changes(), clientAPIKey.changes(), ::SyncServer)
            .distinctUntilChanged()

    /**
     * Forgets the manga tombstones the server acknowledged, leaving any key recorded since the
     * request was built pending. Values that cannot be decoded are kept as they are rather than
     * thrown away with the acknowledged ones.
     */
    fun forgetDeletedManga(keys: Collection<String>) {
        synchronized(tombstoneLock) {
            // KUN -->
            // Compare normalized keys so the canonical key the server acknowledges removes a raw
            // entry queued by an older build too.
            val forgotten = keys.mapNotNullTo(mutableSetOf()) { key ->
                mangaKeyOf(key)?.let { (sourceId, url) -> mangaTombstoneKey(sourceId, url) }
            }
            // KUN <--
            val pending = pendingDeletedMangaKeys.get()
            val remaining = pending.filterNot { encoded ->
                // KUN -->
                val parsed = parsePendingMangaDeletion(encoded) ?: return@filterNot false
                parsed.key in forgotten
                // KUN <--
            }
            if (remaining.size != pending.size) pendingDeletedMangaKeys.set(remaining.toSet())
        }
    }
    // KUN <--
    // SY <--

    fun getSyncSettings(): SyncSettings {
        return SyncSettings(
            libraryEntries = preferenceStore.getBoolean("sync_library_entries", true).get(),
            categories = preferenceStore.getBoolean("sync_categories", true).get(),
            chapters = preferenceStore.getBoolean("sync_chapters", true).get(),
            tracking = preferenceStore.getBoolean("sync_tracking", true).get(),
            history = preferenceStore.getBoolean("sync_history", true).get(),
            appSettings = preferenceStore.getBoolean("sync_appSettings", true).get(),
            extensionStores = preferenceStore.getBoolean("sync_extensionStores", true).get(),
            sourceSettings = preferenceStore.getBoolean("sync_sourceSettings", true).get(),
            privateSettings = preferenceStore.getBoolean("sync_privateSettings", true).get(),

            // SY -->
            customInfo = preferenceStore.getBoolean("sync_customInfo", true).get(),
            readEntries = preferenceStore.getBoolean("sync_readEntries", true).get(),
            savedSearchesFeeds = preferenceStore.getBoolean("sync_savedSearchesFeeds", true).get(),
            // KUN -->
            sourceCategories = preferenceStore.getBoolean("sync_sourceCategories", true).get(),
            // KUN <--
            // SY <--
            // KUN -->
            syncPinnedSources = this.syncPinnedSources.get(),
            // KUN <--
        )
    }

    fun setSyncSettings(syncSettings: SyncSettings) {
        preferenceStore.getBoolean("sync_library_entries", true).set(syncSettings.libraryEntries)
        preferenceStore.getBoolean("sync_categories", true).set(syncSettings.categories)
        preferenceStore.getBoolean("sync_chapters", true).set(syncSettings.chapters)
        preferenceStore.getBoolean("sync_tracking", true).set(syncSettings.tracking)
        preferenceStore.getBoolean("sync_history", true).set(syncSettings.history)
        preferenceStore.getBoolean("sync_appSettings", true).set(syncSettings.appSettings)
        preferenceStore.getBoolean("sync_extensionStores", true).set(syncSettings.extensionStores)
        preferenceStore.getBoolean("sync_sourceSettings", true).set(syncSettings.sourceSettings)
        preferenceStore.getBoolean("sync_privateSettings", true).set(syncSettings.privateSettings)

        // SY -->
        preferenceStore.getBoolean("sync_customInfo", true).set(syncSettings.customInfo)
        preferenceStore.getBoolean("sync_readEntries", true).set(syncSettings.readEntries)
        preferenceStore.getBoolean("sync_savedSearchesFeeds", true).set(syncSettings.savedSearchesFeeds)
        // KUN -->
        preferenceStore.getBoolean("sync_sourceCategories", true).set(syncSettings.sourceCategories)
        // KUN <--
        // SY <--
        // KUN -->
        syncPinnedSources.set(syncSettings.syncPinnedSources)
        // KUN <--
    }

    fun getSyncTriggerOptions(): SyncTriggerOptions {
        return SyncTriggerOptions(
            syncOnChapterRead = preferenceStore.getBoolean("sync_on_chapter_read", false).get(),
            syncOnChapterOpen = preferenceStore.getBoolean("sync_on_chapter_open", false).get(),
            syncOnAppStart = preferenceStore.getBoolean("sync_on_app_start", false).get(),
            syncOnAppResume = preferenceStore.getBoolean("sync_on_app_resume", false).get(),
        )
    }

    fun setSyncTriggerOptions(syncTriggerOptions: SyncTriggerOptions) {
        preferenceStore.getBoolean("sync_on_chapter_read", false)
            .set(syncTriggerOptions.syncOnChapterRead)
        preferenceStore.getBoolean("sync_on_chapter_open", false)
            .set(syncTriggerOptions.syncOnChapterOpen)
        preferenceStore.getBoolean("sync_on_app_start", false)
            .set(syncTriggerOptions.syncOnAppStart)
        preferenceStore.getBoolean("sync_on_app_resume", false)
            .set(syncTriggerOptions.syncOnAppResume)
    }

    // KMK -->
    val showSyncingProgressBanner = preferenceStore.getBoolean(
        Preference.appStateKey("pref_show_syncing_progress_banner_key"),
        true,
    )
    // KMK <--
}

/**
 * KUN -->
 * The configured sync server: which service, which host and which API key. A change to any of the
 * three is a different server, so the tombstones queued for the old one no longer apply.
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1718).
 */
data class SyncServer(val service: Int, val host: String, val apiKey: String) {
    // The key would end up in a log line otherwise.
    override fun toString() = "SyncServer(service=$service, host=$host)"
}
