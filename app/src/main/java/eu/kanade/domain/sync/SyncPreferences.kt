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
import tachiyomi.core.common.preference.DeferredPreference
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.deferPreferenceWrites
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
    val pendingDeletedChapterKeys = /* KNS --> */ DeferredPreference( /* KNS <-- */
        preferenceStore.getStringSet(
            Preference.appStateKey("sync_pending_deleted_chapter_keys"),
            emptySet(),
        ),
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
    fun syncsItems(): Boolean = /* KNS --> */ isSyncYomiV2() /* KNS <-- */ && serverSupportsItems.get()

    /** Whether the configured server merges an upload for us (SyncYomi protocol v2 on the probed host). */
    // KNS --> The Google Drive file is merged with the same rules, by this device
    fun mergesOnServer(): Boolean = isSyncYomiV2() || syncsWithGoogleDrive()

    fun syncsWithGoogleDrive(): Boolean = syncService.get() == SyncManager.SyncService.GOOGLE_DRIVE.value
    // KNS <--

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
        // KNS --> The Drive file remembers removed reads like SyncYomi does
        if (syncsWithGoogleDrive() && getSyncSettings().history) return HistoryTombstoneDeliverability.DELIVERABLE
        // KNS <--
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
        if (uid == 0L || /* KNS --> */ !mergesOnServer() /* KNS <-- */) return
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
        if (uid == 0L || /* KNS --> */ !mergesOnServer() /* KNS <-- */ || !getSyncSettings().sourceCategories) return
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
        if (deletions.isEmpty() || /* KNS --> */ !mergesOnServer() /* KNS <-- */) return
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
            // KNS -->
            // An unreadable entry is kept as it is: only parsed entries are ever replaced.
            val replaced = mutableSetOf<String>()
            val newest = expanded.toMutableMap()
            pendingChaptersMatching(pending, rememberedKeys).forEach { encoded ->
                val parsed = parsePendingChapterDeletion(encoded) ?: return@forEach
                if (parsed.key in rememberedKeys) {
                    replaced += encoded
                    newest.mergeNewest(parsed) { it.atSeconds }
                }
            }
            val encodedIncoming = newest.values.mapTo(mutableSetOf()) { it.encode() }
            replacePendingChapters(pending, removed = replaced, added = encodedIncoming)
            // KNS <--
        }
    }

    /**
     * The queued chapter deletions with their action times, decoded. An entry that cannot be read
     * is left out; untimed legacy entries decode with a null time.
     */
    internal fun pendingChapterDeletions(): List<PendingChapterDeletion> =
        pendingDeletedChapterKeys.get().mapNotNull(::parsePendingChapterDeletion)

    /** The queued manga and chapter tombstone sets read together under the tombstone lock. */
    internal data class PendingTombstoneSnapshot(
        val mangaKeys: Set<String>,
        val chapterKeys: Set<String>,
    )

    /**
     * Reads both pending queues atomically so a live-row sweep can query candidate rows and then
     * verify no tombstone was queued or acknowledged meanwhile before applying its decisions.
     */
    internal fun pendingTombstoneSnapshot(): PendingTombstoneSnapshot =
        synchronized(tombstoneLock) {
            PendingTombstoneSnapshot(
                mangaKeys = pendingDeletedMangaKeys.get(),
                chapterKeys = pendingDeletedChapterKeys.get(),
            )
        }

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
        synchronized(tombstoneLock) {
            cancelDeletedChaptersLocked(pendingDeletedChapterKeys.get(), keys)
        }
    }

    private fun cancelDeletedChaptersLocked(pending: Set<String>, keys: Collection<String>) {
        if (pending.isEmpty() || keys.isEmpty()) return
        // Index the pending queue by every alias once instead of expanding every incoming key
        // into one large target set and then re-expanding every pending entry against it.
        val pendingByAlias = HashMap<String, MutableSet<String>>()
        pending.forEach { encoded ->
            val parsed = parsePendingChapterDeletion(encoded)
            if (parsed == null) {
                pendingByAlias.getOrPut(encoded) { mutableSetOf() }.add(encoded)
            } else {
                chapterDeletionKeys(parsed.key).forEach { alias ->
                    pendingByAlias.getOrPut(alias) { mutableSetOf() }.add(encoded)
                }
            }
        }
        val matched = HashSet<String>()
        keys.forEach { key ->
            chapterDeletionKeys(key).forEach { alias ->
                pendingByAlias[alias]?.let { matched += it }
            }
        }
        if (matched.isEmpty()) return
        val remaining = pending.filterNot { it in matched }
        if (remaining.size != pending.size) pendingDeletedChapterKeys.set(remaining.toSet())
    }

    /**
     * Cancels queued chapter tombstones for rows an explicit restore has made live locally again.
     * The pending queue is read, its emptiness checked and the cancellation keys built lazily from
     * the decoded queue all under the tombstone lock, so no edit can interleave with the decision.
     * An empty queue therefore skips decoding and never calls [keysFor].
     */
    internal fun cancelRestoredChapterTombstones(
        keysFor: (List<PendingChapterDeletion>) -> Collection<String>,
    ) {
        synchronized(tombstoneLock) {
            val pending = pendingDeletedChapterKeys.get()
            if (pending.isEmpty()) return
            val parsed = pending.mapNotNull(::parsePendingChapterDeletion)
            if (parsed.isEmpty()) return
            cancelDeletedChaptersLocked(pending, keysFor(parsed))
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
        synchronized(tombstoneLock) {
            cancelDeletedChaptersForNewerRowsLocked(pendingDeletedChapterKeys.get(), liveRows)
        }
    }

    private fun cancelDeletedChaptersForNewerRowsLocked(
        pending: Set<String>,
        liveRows: Collection<LiveTombstoneKey>,
    ) {
        if (pending.isEmpty() || liveRows.isEmpty()) return
        val parsedPending = LinkedHashMap<String, PendingChapterDeletion>()
        val targetKeys = HashSet<String>()
        pendingChaptersMatching(pending, /* KNS --> */ liveRows.map { it.key } /* KNS <-- */).forEach { encoded ->
            val parsed = parsePendingChapterDeletion(encoded) ?: return@forEach
            parsedPending[encoded] = parsed
            chapterDeletionKeys(parsed.key).forEach { targetKeys += it }
        }
        if (parsedPending.isEmpty()) return
        // Record only live times for the small pending target set, never a map over all rows.
        val liveAtByTarget = HashMap<String, Long>()
        liveRows.forEach { row ->
            val at = row.lastModifiedAt
            chapterDeletionKeys(row.key).forEach { target ->
                if (target in targetKeys) {
                    val current = liveAtByTarget[target]
                    if (current == null || at > current) liveAtByTarget[target] = at
                }
            }
        }
        // KNS -->
        val cancelled = parsedPending.filterValues { parsed ->
            val liveAt = chapterDeletionKeys(parsed.key).mapNotNull(liveAtByTarget::get).maxOrNull()
                ?: return@filterValues false
            liveAt.isNewerThanTombstone(parsed.atSeconds)
        }.keys
        if (cancelled.isNotEmpty()) replacePendingChapters(pending, removed = cancelled, added = emptySet())
        // KNS <--
    }

    // KNS -->
    /** The entries of one [source] set by every key (raw and canonical alias) they can be matched with. */
    private class PendingChapterIndex(var source: Set<String>) {
        private val byKey = HashMap<String, MutableSet<String>>()

        init {
            source.forEach(::add)
        }

        fun add(encoded: String) = keysOf(encoded).forEach { byKey.getOrPut(it) { mutableSetOf() }.add(encoded) }

        fun remove(encoded: String) = keysOf(encoded).forEach { key ->
            val entries = byKey[key] ?: return@forEach
            entries.remove(encoded)
            if (entries.isEmpty()) byKey.remove(key)
        }

        fun matching(keys: Collection<String>): Set<String> = keys
            .flatMap(::chapterDeletionKeys)
            .flatMapTo(mutableSetOf()) { byKey[it].orEmpty() }

        private fun keysOf(encoded: String): List<String> =
            parsePendingChapterDeletion(encoded)?.let { chapterDeletionKeys(it.key) }.orEmpty()
    }

    /** Only kept while [deferLibraryUpdateWrites] runs; guarded by [tombstoneLock]. */
    private var pendingChapterIndex: PendingChapterIndex? = null

    /**
     * The entries of [pending] that can concern [keys]. A library update asks this for every entry with changed
     * chapters, and going through a long queue each time costs far more than the update itself, so it is indexed then.
     */
    private fun pendingChaptersMatching(pending: Set<String>, keys: Collection<String>): Set<String> {
        if (!pendingDeletedChapterKeys.isDeferring) return pending
        // A queue changed in any other way is another set, and indexed again
        val index = pendingChapterIndex?.takeIf { it.source === pending }
            ?: PendingChapterIndex(pending).also { pendingChapterIndex = it }
        return index.matching(keys)
    }

    private fun replacePendingChapters(pending: Set<String>, removed: Set<String>, added: Set<String>) {
        val updated = HashSet(pending)
        updated.removeAll(removed)
        updated.addAll(added)
        pendingDeletedChapterKeys.set(updated)
        pendingChapterIndex?.takeIf { it.source === pending }?.let { index ->
            removed.forEach(index::remove)
            added.forEach(index::add)
            index.source = updated
        }
    }

    /**
     * Runs a library update with the chapter deletions it queues, and [others], saved now and then instead of for every
     * entry. A deletion lost because the app was killed is queued again by the next update if sync brings the chapter
     * back.
     */
    suspend fun <R> deferLibraryUpdateWrites(vararg others: DeferredPreference<*>, block: suspend () -> R): R = try {
        deferPreferenceWrites(pendingDeletedChapterKeys, *others, block = block)
    } finally {
        synchronized(tombstoneLock) { pendingChapterIndex = null }
    }
    // KNS <--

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
        if (deletions.isEmpty() || /* KNS --> */ !mergesOnServer() /* KNS <-- */ || !getSyncSettings().libraryEntries) return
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
        synchronized(tombstoneLock) {
            cancelDeletedMangaLocked(pendingDeletedMangaKeys.get(), keys)
        }
    }

    private fun cancelDeletedMangaLocked(pending: Set<String>, keys: Collection<String>) {
        if (pending.isEmpty() || keys.isEmpty()) return
        // Index the pending queue by every alias once instead of expanding every incoming key
        // into one large target set and then re-expanding every pending entry against it.
        val pendingByAlias = HashMap<String, MutableSet<String>>()
        pending.forEach { encoded ->
            val parsed = parsePendingMangaDeletion(encoded)
            if (parsed == null) {
                pendingByAlias.getOrPut(encoded) { mutableSetOf() }.add(encoded)
            } else {
                mangaDeletionKeys(parsed.key).forEach { alias ->
                    pendingByAlias.getOrPut(alias) { mutableSetOf() }.add(encoded)
                }
            }
        }
        val matched = HashSet<String>()
        keys.forEach { key ->
            mangaDeletionKeys(key).forEach { alias ->
                pendingByAlias[alias]?.let { matched += it }
            }
        }
        if (matched.isEmpty()) return
        val remaining = pending.filterNot { it in matched }
        if (remaining.size != pending.size) pendingDeletedMangaKeys.set(remaining.toSet())
    }

    /**
     * Cancels queued manga tombstones for rows an explicit restore has made live locally again.
     * The pending queue is read, its emptiness checked and the cancellation keys built lazily from
     * the decoded queue all under the tombstone lock, so no edit can interleave with the decision.
     * An empty queue therefore skips decoding and never calls [keysFor].
     */
    internal fun cancelRestoredMangaTombstones(
        keysFor: (List<PendingMangaDeletion>) -> Collection<String>,
    ) {
        synchronized(tombstoneLock) {
            val pending = pendingDeletedMangaKeys.get()
            if (pending.isEmpty()) return
            val parsed = pending.mapNotNull(::parsePendingMangaDeletion)
            if (parsed.isEmpty()) return
            cancelDeletedMangaLocked(pending, keysFor(parsed))
        }
    }

    /**
     * Cancels a queued manga tombstone for a live local row only when the live row is strictly
     * newer than the deletion it records; see [cancelDeletedChaptersForNewerRows] for the exact
     * comparison, the untimed/legacy rule and why the live sweep must not cancel an equal-time
     * tombstone. Explicit restores use [cancelDeletedManga] instead.
     */
    internal fun cancelDeletedMangaForNewerRows(liveRows: Collection<LiveTombstoneKey>) {
        synchronized(tombstoneLock) {
            cancelDeletedMangaForNewerRowsLocked(pendingDeletedMangaKeys.get(), liveRows)
        }
    }

    private fun cancelDeletedMangaForNewerRowsLocked(
        pending: Set<String>,
        liveRows: Collection<LiveTombstoneKey>,
    ) {
        if (pending.isEmpty() || liveRows.isEmpty()) return
        val parsedPending = LinkedHashMap<String, PendingMangaDeletion>()
        val targetKeys = HashSet<String>()
        pending.forEach { encoded ->
            val parsed = parsePendingMangaDeletion(encoded) ?: return@forEach
            parsedPending[encoded] = parsed
            mangaDeletionKeys(parsed.key).forEach { targetKeys += it }
        }
        if (parsedPending.isEmpty()) return
        // Record only live times for the small pending target set, never a map over all rows.
        val liveAtByTarget = HashMap<String, Long>()
        liveRows.forEach { row ->
            val at = row.lastModifiedAt
            mangaDeletionKeys(row.key).forEach { target ->
                if (target in targetKeys) {
                    val current = liveAtByTarget[target]
                    if (current == null || at > current) liveAtByTarget[target] = at
                }
            }
        }
        val remaining = pending.filterNot { encoded ->
            val parsed = parsedPending[encoded] ?: return@filterNot false
            val liveAt = mangaDeletionKeys(parsed.key).mapNotNull(liveAtByTarget::get).maxOrNull()
                ?: return@filterNot false
            liveAt.isNewerThanTombstone(parsed.atSeconds)
        }
        if (remaining.size != pending.size) pendingDeletedMangaKeys.set(remaining.toSet())
    }

    /**
     * Applies a pending-driven live-row sweep only when both queues still equal [snapshot].
     * Returns false when a queue changed while the candidates were queried, so the caller retries
     * from a fresh snapshot instead of missing a concurrently queued tombstone or acting on stale
     * candidate rows. Existing strict timestamp, untimed and unreadable rules decide each entry.
     */
    internal fun applyLiveTombstoneSweep(
        snapshot: PendingTombstoneSnapshot,
        liveMangaRows: Collection<LiveTombstoneKey>,
        liveChapterRows: Collection<LiveTombstoneKey>,
    ): Boolean {
        synchronized(tombstoneLock) {
            val pendingManga = pendingDeletedMangaKeys.get()
            val pendingChapters = pendingDeletedChapterKeys.get()
            if (pendingManga != snapshot.mangaKeys || pendingChapters != snapshot.chapterKeys) {
                return false
            }
            applyLiveTombstoneSweepLocked(
                pendingManga,
                pendingChapters,
                liveMangaRows,
                liveChapterRows,
            )
            return true
        }
    }

    /**
     * Bounded-retry exhaustion fallback: applies the same strict live-row cancellation rules to
     * whatever both pending queues hold now, without requiring snapshot equality.
     *
     * The live rows were fetched against an earlier queue, so a deletion queued meanwhile carries
     * the row's own modification time and is not strictly older than the live snapshot; the strict
     * timestamp rule keeps it queued, as it does an untimed tombstone or a live row with no time.
     * Only unreadable entries and every other pending key are preserved untouched. This is a safety
     * net after retries are exhausted, so a stale tombstone cannot be sent as a server deletion
     * merely because the queue kept changing; it never reads candidates or performs a query.
     */
    internal fun applyLiveTombstoneSweepToCurrentQueues(
        liveMangaRows: Collection<LiveTombstoneKey>,
        liveChapterRows: Collection<LiveTombstoneKey>,
    ) {
        synchronized(tombstoneLock) {
            applyLiveTombstoneSweepLocked(
                pendingManga = pendingDeletedMangaKeys.get(),
                pendingChapters = pendingDeletedChapterKeys.get(),
                liveMangaRows = liveMangaRows,
                liveChapterRows = liveChapterRows,
            )
        }
    }

    private fun applyLiveTombstoneSweepLocked(
        pendingManga: Set<String>,
        pendingChapters: Set<String>,
        liveMangaRows: Collection<LiveTombstoneKey>,
        liveChapterRows: Collection<LiveTombstoneKey>,
    ) {
        if (pendingManga.isNotEmpty() && liveMangaRows.isNotEmpty()) {
            cancelDeletedMangaForNewerRowsLocked(pendingManga, liveMangaRows)
        }
        if (pendingChapters.isNotEmpty() && liveChapterRows.isNotEmpty()) {
            cancelDeletedChaptersForNewerRowsLocked(pendingChapters, liveChapterRows)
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
            // KNS -->
            pendingUnlinkedTrackerKeys.set(emptySet())
            // KNS <--
        }
    }

    // KNS -->
    /** Trackers unlinked here, as `<source>|<manga url>\u001f<tracker id>`, until the Google Drive file has them. */
    private val pendingUnlinkedTrackerKeys = preferenceStore.getStringSet(
        Preference.appStateKey("sync_drive_pending_unlinked_trackers"),
        emptySet(),
    )

    fun pendingUnlinkedTrackers(): Set<String> = pendingUnlinkedTrackerKeys.get()

    fun rememberUnlinkedTracker(key: String) {
        if (!syncsWithGoogleDrive() || !getSyncSettings().tracking) return
        synchronized(tombstoneLock) { pendingUnlinkedTrackerKeys.set(pendingUnlinkedTrackerKeys.get() + key) }
    }

    fun forgetUnlinkedTrackers(keys: Collection<String>) {
        if (keys.isEmpty()) return
        synchronized(tombstoneLock) { pendingUnlinkedTrackerKeys.set(pendingUnlinkedTrackerKeys.get() - keys.toSet()) }
    }

    /** The number of the Google Drive upload this device last applied; 0 before its first sync with the Drive file. */
    val driveSeq = preferenceStore.getLong(Preference.appStateKey("sync_drive_seq"), 0L)

    /** Epoch seconds of the start of the last sync the Drive file has everything of. */
    val drivePushedAt = preferenceStore.getLong(Preference.appStateKey("sync_drive_pushed_at"), 0L)

    /** Which restored copy this device's library descends from; blank until one has been restored. */
    val driveGeneration = preferenceStore.getString(Preference.appStateKey("sync_drive_generation"), "")

    /** A copy another device restored, which waits for the user to let it replace this library. */
    val drivePendingGeneration = preferenceStore.getString(Preference.appStateKey("sync_drive_pending_generation"), "")

    /** The name of the device that restored it. */
    val driveRestoredBy = preferenceStore.getString(Preference.appStateKey("sync_drive_restored_by"), "")

    /** The restored copy the user agreed to; kept until it has fully replaced this library. */
    val driveApprovedGeneration = preferenceStore.getString(
        Preference.appStateKey("sync_drive_approved_generation"),
        "",
    )

    /** The older copy the user asked to restore on the next sync. */
    val driveCopyToRestore = preferenceStore.getString(Preference.appStateKey("sync_drive_copy_to_restore"), "")

    /** A digest of the settings last received, so ones this device can't hold aren't applied on every sync. */
    val driveAppliedSettings = preferenceStore.getString(Preference.appStateKey("sync_drive_applied_settings"), "")

    /** Saved searches, feeds and extension stores held after the last sync, as `<kind>\u001f<key>`. */
    val driveRows = preferenceStore.getStringSet(Preference.appStateKey("sync_drive_rows"), emptySet())

    /** The Drive file last synced with. Another one, after a purge or with another account, starts over. */
    val driveFileId = preferenceStore.getString(Preference.appStateKey("sync_drive_file_id"), "")

    /** Starts over with the Drive file, as a device that never synced with it. */
    fun forgetDriveState() {
        listOf(driveSeq, drivePushedAt, driveGeneration, drivePendingGeneration, driveApprovedGeneration)
            .forEach { it.delete() }
        listOf(driveCopyToRestore, driveAppliedSettings, driveRows, driveFileId).forEach { it.delete() }
    }

    /** Makes a backup file of the library before every sync. */
    val backupBeforeSync = preferenceStore.getBoolean("sync_backup_before", true)
    // KNS <--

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
