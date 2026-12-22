package eu.kanade.domain.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.sync.ItemId
import eu.kanade.tachiyomi.data.sync.LiveTombstoneKey
import eu.kanade.tachiyomi.data.sync.PendingChapterDeletion
import eu.kanade.tachiyomi.data.sync.PendingMangaDeletion
import eu.kanade.tachiyomi.data.sync.PendingSourceCategoryDeletion
import eu.kanade.tachiyomi.data.sync.SettingsRecord
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncedItem
import eu.kanade.tachiyomi.data.sync.chapterDeletionKeys
import eu.kanade.tachiyomi.data.sync.decodeSyncedItems
import eu.kanade.tachiyomi.data.sync.decodeSyncedSettings
import eu.kanade.tachiyomi.data.sync.encodeEntries
import eu.kanade.tachiyomi.data.sync.encodeSettingEntries
import eu.kanade.tachiyomi.data.sync.mangaDeletionKeys
import eu.kanade.tachiyomi.data.sync.models.SyncTriggerOptions
import eu.kanade.tachiyomi.data.sync.parsePendingChapterDeletion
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
    /**
     * Chapter keys a source dropped, kept until the server acknowledges the tombstone.
     *
     * Each entry is a [PendingChapterDeletion] encoding (`@<atSeconds>|<key>` or a bare key written
     * by an older build, which decodes as untimed). Keys stay opaque and are never normalized on
     * read.
     */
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

    /**
     * Whether the one-time Hitomi repair has already quarantined the ambiguous pre-fix Hitomi
     * manga/chapter tombstone queues. App-state only, so it never lands in a backup or a sync.
     */
    private val hitomiPendingQueueQuarantined = preferenceStore.getBoolean(
        Preference.appStateKey("sync_hitomi_pending_queue_quarantined"),
        false,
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

    /**
     * Keeps the newest timestamp for one tombstone key: a timed entry always beats an untimed
     * one, and equal timestamps keep the existing entry unchanged.
     */
    private fun <T> MutableMap<String, T>.mergeNewest(candidate: T, atSeconds: (T) -> Long?) {
        val key = when (candidate) {
            is PendingChapterDeletion -> candidate.key
            is PendingMangaDeletion -> candidate.key
            else -> error("unexpected tombstone type")
        }
        val current = this[key]
        if (current == null) {
            this[key] = candidate
            return
        }
        val currentAt = atSeconds(current) ?: Long.MIN_VALUE
        val candidateAt = atSeconds(candidate) ?: Long.MIN_VALUE
        if (candidateAt > currentAt) this[key] = candidate
    }

    /**
     * Expands live row keys to the same raw/canonical tombstone key space as the pending queue and
     * maps each target to the newest modification time seen for it (0 when the row has none).
     */
    private fun liveRowTimesByTombstoneKey(
        liveRows: Collection<LiveTombstoneKey>,
        deletionKeys: (String) -> List<String>,
    ): Map<String, Long> {
        val times = HashMap<String, Long>()
        liveRows.forEach { row ->
            val at = row.lastModifiedAt
            deletionKeys(row.key).forEach { target ->
                val current = times[target]
                if (current == null || at > current) times[target] = at
            }
        }
        return times
    }

    /**
     * Whether a live row modified at this time is provably newer than a queued tombstone. A row
     * without a positive time is never newer; an untimed tombstone counts as time 0, so only a
     * live row that is known to have been modified after it cancels it.
     */
    private fun Long.isNewerThanTombstone(tombstoneAtSeconds: Long?): Boolean =
        this > 0 && this > (tombstoneAtSeconds ?: 0L)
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
     *
     * Kept as the untimed entry point for older callers; a legacy Hitomi chapter key queues both
     * its raw key and its canonical alias, untimed.
     */
    // KUN <--
    fun rememberDeletedChapters(keys: Collection<String>) {
        // KUN -->
        rememberDeletedChapters(keys.map { PendingChapterDeletion(it, null) })
        // KUN <--
    }

    // KUN -->
    /**
     * Remembers locally deleted chapter rows, with the action time each was deleted at.
     *
     * A legacy Hitomi row queues both its own raw key and its canonical alias with the same action
     * time; a canonical Hitomi row and every non-Hitomi row queue only their own key. Entries are
     * opaque: nothing already queued is rewritten, and unreadable entries are kept as they are.
     */
    internal fun rememberDeletedChapters(deletions: List<PendingChapterDeletion>) {
        if (deletions.isEmpty() || !isSyncYomiV2()) return
        val expanded = linkedMapOf<String, PendingChapterDeletion>()
        deletions.forEach { deletion ->
            chapterDeletionKeys(deletion.key).forEach { key ->
                // Duplicate legacy and canonical inputs can carry different times for the same
                // alias; never let the older one overwrite the newest time this device knows.
                expanded.mergeNewest(PendingChapterDeletion(key, deletion.atSeconds)) { it.atSeconds }
            }
        }
        val rememberedKeys = expanded.keys
        synchronized(tombstoneLock) {
            val pending = pendingDeletedChapterKeys.get()
            val kept = pending.filterNot { encoded ->
                // An unreadable entry is kept as it is: filterNot drops only an entry the predicate
                // says to remove, so `false` preserves it.
                val parsed = parsePendingChapterDeletion(encoded) ?: return@filterNot false
                parsed.key in rememberedKeys
            }
            val newest = expanded.toMutableMap()
            pending.forEach { encoded ->
                val parsed = parsePendingChapterDeletion(encoded) ?: return@forEach
                if (parsed.key in rememberedKeys) {
                    newest.mergeNewest(parsed) { it.atSeconds }
                }
            }
            val encodedIncoming = newest.values.mapTo(mutableSetOf()) { it.encode() }
            pendingDeletedChapterKeys.set(kept.toSet() + encodedIncoming)
        }
    }

    /**
     * The queued chapter deletions with their action times, decoded. An entry that cannot be read
     * is left out; untimed legacy entries decode with a null time.
     */
    internal fun pendingChapterDeletions(): List<PendingChapterDeletion> =
        pendingDeletedChapterKeys.get().mapNotNull(::parsePendingChapterDeletion)

    /**
     * The queued chapter keys, raw and without normalization. Unreadable entries stay in the set
     * as they are, so callers that only need the key set keep seeing the whole queue.
     */
    internal fun pendingDeletedChapters(): Set<String> =
        pendingDeletedChapterKeys.get().mapTo(mutableSetOf()) { encoded ->
            parsePendingChapterDeletion(encoded)?.key ?: encoded
        }

    /**
     * Runs the one-time quarantine of the pending manga and chapter tombstone queues under the
     * tombstone lock and records it with an app-state marker, so a concurrent queue edit cannot be
     * lost and a later repair rerun no longer touches queues written by the fixed build. Each queue
     * is written back only when its rewrite actually changed it. Returns whether it ran.
     */
    internal fun quarantinePreFixHitomiTombstones(
        manga: (Set<String>) -> Set<String>,
        chapters: (Set<String>) -> Set<String>,
    ): Boolean {
        synchronized(tombstoneLock) {
            if (hitomiPendingQueueQuarantined.get()) return false
            val currentManga = pendingDeletedMangaKeys.get()
            val rewrittenManga = manga(currentManga)
            if (rewrittenManga != currentManga) pendingDeletedMangaKeys.set(rewrittenManga)
            val currentChapters = pendingDeletedChapterKeys.get()
            val rewrittenChapters = chapters(currentChapters)
            if (rewrittenChapters != currentChapters) pendingDeletedChapterKeys.set(rewrittenChapters)
            hitomiPendingQueueQuarantined.set(true)
            return true
        }
    }

    /**
     * Forgets exact chapter keys the server acknowledged, so a live chapter is never tombstoned.
     * Matching is exact on the stored raw key: no alias normalization and no in-place rewrite.
     */
    // KUN <--
    fun forgetDeletedChapters(keys: Collection<String>) {
        // KUN -->
        if (keys.isEmpty()) return
        val forgotten = keys.toSet()
        synchronized(tombstoneLock) {
            val pending = pendingDeletedChapterKeys.get()
            val remaining = pending.filterNot { encoded ->
                val key = parsePendingChapterDeletion(encoded)?.key ?: encoded
                key in forgotten
            }
            if (remaining.size != pending.size) pendingDeletedChapterKeys.set(remaining.toSet())
        }
        // KUN <--
    }

    // KUN -->
    /**
     * Cancels every queued chapter tombstone for a local chapter that was re-added or updated:
     * both the raw key and the canonical Hitomi alias, whichever form either side carries, so no
     * stale alias lingers to delete a live row.
     */
    fun cancelDeletedChapters(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val targets = keys.flatMapTo(mutableSetOf()) { chapterDeletionKeys(it) }
        synchronized(tombstoneLock) {
            val pending = pendingDeletedChapterKeys.get()
            val remaining = pending.filterNot { encoded ->
                val parsed = parsePendingChapterDeletion(encoded)
                if (parsed == null) {
                    encoded in targets
                } else {
                    chapterDeletionKeys(parsed.key).any { it in targets }
                }
            }
            if (remaining.size != pending.size) pendingDeletedChapterKeys.set(remaining.toSet())
        }
    }

    /**
     * Cancels a queued chapter tombstone for a live local row only when the live row is strictly
     * newer than the deletion the tombstone records.
     *
     * A snapshot of live rows taken before a concurrent deletion committed still names the row with
     * the same modification time the deletion queues, so an equal (or older) live row leaves the
     * fresh tombstone queued. A row re-added or touched afterwards is newer and cancels the stale
     * tombstone, raw and canonical Hitomi aliases matched on either side. An untimed tombstone
     * counts as time 0 and an untimed live row never cancels anything, so legacy entries are only
     * cancelled by a row known to be newer. An unreadable queued entry is left untouched.
     *
     * Explicit restores use [cancelDeletedChapters] instead: the user asked for that row back, so
     * it cancels the tombstone even when the restored copy carries an older backup timestamp.
     */
    internal fun cancelDeletedChaptersForNewerRows(liveRows: Collection<LiveTombstoneKey>) {
        if (liveRows.isEmpty()) return
        val liveAtByTarget = liveRowTimesByTombstoneKey(liveRows, ::chapterDeletionKeys)
        synchronized(tombstoneLock) {
            val pending = pendingDeletedChapterKeys.get()
            val remaining = pending.filterNot { encoded ->
                val parsed = parsePendingChapterDeletion(encoded) ?: return@filterNot false
                val liveAt = chapterDeletionKeys(parsed.key).mapNotNull(liveAtByTarget::get).maxOrNull()
                    ?: return@filterNot false
                liveAt.isNewerThanTombstone(parsed.atSeconds)
            }
            if (remaining.size != pending.size) pendingDeletedChapterKeys.set(remaining.toSet())
        }
    }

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
     * A legacy Hitomi row queues both its own raw key and its canonical alias with the same action
     * time; a canonical Hitomi row and every non-Hitomi row queue only their own key. Nothing
     * already queued is normalized or rewritten in place.
     *
     * A device with library sync disabled does not manage the server's library rows, so it must not
     * record manga tombstones either; they would delete rows it never uploaded.
     */
    internal fun rememberDeletedManga(deletions: Collection<PendingMangaDeletion>) {
        if (deletions.isEmpty() || !isSyncYomiV2() || !getSyncSettings().libraryEntries) return
        val expanded = linkedMapOf<String, PendingMangaDeletion>()
        deletions.forEach { deletion ->
            mangaDeletionKeys(deletion.key).forEach { key ->
                // Duplicate legacy and canonical inputs can carry different times for the same
                // alias; never let the older one overwrite the newest time this device knows.
                expanded.mergeNewest(PendingMangaDeletion(key, deletion.atSeconds)) { it.atSeconds }
            }
        }
        val rememberedKeys = expanded.keys
        synchronized(tombstoneLock) {
            // A key deleted twice keeps one entry, the newest time this device knows. Unreadable
            // entries are preserved rather than thrown away with the replaced keys.
            val pending = pendingDeletedMangaKeys.get()
            val kept = pending.filterNot { encoded ->
                // An unreadable entry is kept as it is: filterNot drops only an entry the predicate
                // says to remove, so `false` preserves it.
                val parsed = parsePendingMangaDeletion(encoded) ?: return@filterNot false
                parsed.key in rememberedKeys
            }
            val newest = expanded.toMutableMap()
            pending.forEach { encoded ->
                val parsed = parsePendingMangaDeletion(encoded) ?: return@forEach
                if (parsed.key in rememberedKeys) {
                    newest.mergeNewest(parsed) { it.atSeconds }
                }
            }
            pendingDeletedMangaKeys.set(kept.toSet() + newest.values.mapTo(mutableSetOf()) { it.encode() })
        }
    }

    /**
     * Cancels every queued manga tombstone for a local manga that was re-added or updated: both
     * the raw key and the canonical Hitomi alias, whichever form either side carries.
     */
    fun cancelDeletedManga(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val targets = keys.flatMapTo(mutableSetOf()) { mangaDeletionKeys(it) }
        synchronized(tombstoneLock) {
            val pending = pendingDeletedMangaKeys.get()
            val remaining = pending.filterNot { encoded ->
                val parsed = parsePendingMangaDeletion(encoded) ?: return@filterNot false
                mangaDeletionKeys(parsed.key).any { it in targets }
            }
            if (remaining.size != pending.size) pendingDeletedMangaKeys.set(remaining.toSet())
        }
    }

    /**
     * Cancels a queued manga tombstone for a live local row only when the live row is strictly
     * newer than the deletion it records; see [cancelDeletedChaptersForNewerRows] for the exact
     * comparison, the untimed/legacy rule and why the live sweep must not cancel an equal-time
     * tombstone. Explicit restores use [cancelDeletedManga] instead.
     */
    internal fun cancelDeletedMangaForNewerRows(liveRows: Collection<LiveTombstoneKey>) {
        if (liveRows.isEmpty()) return
        val liveAtByTarget = liveRowTimesByTombstoneKey(liveRows, ::mangaDeletionKeys)
        synchronized(tombstoneLock) {
            val pending = pendingDeletedMangaKeys.get()
            val remaining = pending.filterNot { encoded ->
                val parsed = parsePendingMangaDeletion(encoded) ?: return@filterNot false
                val liveAt = mangaDeletionKeys(parsed.key).mapNotNull(liveAtByTarget::get).maxOrNull()
                    ?: return@filterNot false
                liveAt.isNewerThanTombstone(parsed.atSeconds)
            }
            if (remaining.size != pending.size) pendingDeletedMangaKeys.set(remaining.toSet())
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
            // Acknowledge exact raw keys only: no alias normalization and no in-place rewrite.
            val forgotten = keys.toSet()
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
