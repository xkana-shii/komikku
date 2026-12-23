package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import komikun.backup.copyForMutation
import komikun.hitomi.HitomiIdentity
import komikun.hitomi.coalesceHitomiBackupMangas
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.service.HistoryTombstoneDeliverability
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.SourceCategory

/**
 * Keeps only manga (and their chapters) modified at or after the last successful upload, which is all a
 * SyncYomi protocol v2 server needs. `lastModifiedAt` is in epoch seconds, set by the database triggers.
 *
 * A manga kept only because of a chapter change is sent with just its changed chapters; the server treats a
 * manga without chapters as "nothing to say about chapters", never "no chapters".
 *
 * Mutates the kept [BackupManga] instances (the backup models are plain classes); callers pass a freshly
 * built backup that is only used for the upload.
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1648).
 */
internal fun changedSince(mangas: List<BackupManga>, since: Long): List<BackupManga> =
    mangas
        .filter { it.lastModifiedAt >= since || it.chapters.any { chapter -> chapter.lastModifiedAt >= since } }
        .onEach { manga -> manga.chapters = manga.chapters.filter { it.lastModifiedAt >= since } }

/** [BackupCategory] has identity equality, and local ids and timestamps differ between devices. */
internal fun categoriesDiffer(local: List<BackupCategory>, remote: List<BackupCategory>): Boolean =
    local.map { it.syncIdentity() }.toSet() != remote.map { it.syncIdentity() }.toSet()

private fun BackupCategory.syncIdentity() = listOf(uid, name, order, flags, version)

// KUN -->
/** [BackupSourceCategory] has identity equality, and local ids and timestamps differ between devices. */
internal fun sourceCategoriesDiffer(
    local: List<BackupSourceCategory>,
    remote: List<BackupSourceCategory>,
): Boolean = local.map { it.syncIdentity() }.toSet() != remote.map { it.syncIdentity() }.toSet()

private fun BackupSourceCategory.syncIdentity() = listOf(uid, name, order, version)

/**
 * A SyncYomi v2 answer omits the source categories unless another device changed them, so an empty
 * list deletes nothing.
 */
internal fun sourceCategoriesDeletedRemotely(
    local: List<SourceCategory>,
    listed: List<BackupSourceCategory>,
): List<SourceCategory> {
    if (listed.isEmpty()) return emptyList()
    val listedUids = listed.map { it.uid }.toSet()
    val listedNames = listed.map { it.name }.toSet()
    return local.filter { it.uid !in listedUids && it.name !in listedNames }
}
// KUN <--

internal fun extensionStoresDiffer(local: List<BackupExtensionStore>, remote: List<BackupExtensionStore>): Boolean =
    local.map { it.syncIdentity() }.toSet() != remote.map { it.syncIdentity() }.toSet()

private fun BackupExtensionStore.syncIdentity() =
    listOf(indexUrl, name, badgeLabel, signingKey, contactWebsite, contactDiscord, isLegacy, extensionListUrl)

/**
 * The key the SyncYomi v2 server stores a chapter under. It must match the server's byte for byte
 * (`<source id>|<manga url>` + 0x1f + `<chapter url>`, see `backup.ChapterKey`), or the server
 * tombstones nothing.
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1658).
 */
internal fun chapterTombstoneKey(sourceId: Long, mangaUrl: String, chapterUrl: String): String {
    // KUN -->
    return "$sourceId|$mangaUrl\u001f$chapterUrl"
    // KUN <--
}

/**
 * The key the SyncYomi v2 server stores a manga under. It must match the server's byte for byte
 * (`<source id>|<manga url>`, see `backup.MangaKey`), or the server tombstones nothing.
 * KUN -->
 * The key is the raw `(sourceId, mangaUrl)` pair, never normalized. Tombstones are matched by
 * exact identity; a legacy Hitomi alias is computed explicitly only when queueing a new deletion.
 * KUN <--
 */
internal fun mangaTombstoneKey(sourceId: Long, mangaUrl: String): String =
    // KUN -->
    "$sourceId|$mangaUrl"
// KUN <--

// KUN -->
/**
 * Rewrites a manga's Hitomi identity in place: the old in-app id maps to the first delegated
 * source and a Hitomi gallery URL becomes canonical, so two peers converge on one key. Non-Hitomi
 * entries are untouched.
 */
internal fun BackupManga.normalizeHitomiIdentity() {
    val (source, url) = HitomiIdentity.normalizeIdentity(this.source, this.url)
    this.source = source
    this.url = url
}

/** The `(source, url)` identity of a manga, normalized for the Hitomi family. */
internal fun normalizedMangaKey(sourceId: Long, url: String): Pair<Long, String> =
    HitomiIdentity.normalizeIdentity(sourceId, url)

/**
 * The tombstone keys a locally deleted manga row queues: its own raw key, plus the canonical
 * Hitomi alias when the row still carries a legacy Hitomi identity (old in-app id or non-canonical
 * URL). A canonical Hitomi row and every non-Hitomi row queue only their own key.
 */
internal fun mangaDeletionKeys(sourceId: Long, mangaUrl: String): List<String> {
    val raw = mangaTombstoneKey(sourceId, mangaUrl)
    val (canonicalSourceId, canonicalUrl) = HitomiIdentity.normalizeIdentity(sourceId, mangaUrl)
    return if (canonicalSourceId == sourceId && canonicalUrl == mangaUrl) {
        listOf(raw)
    } else {
        listOf(raw, mangaTombstoneKey(canonicalSourceId, canonicalUrl))
    }
}

/** [mangaDeletionKeys] for an encoded raw manga key; an unreadable key stays as it is. */
internal fun mangaDeletionKeys(key: String): List<String> =
    mangaKeyOf(key)?.let { (sourceId, url) -> mangaDeletionKeys(sourceId, url) } ?: listOf(key)

/**
 * The tombstone keys a locally deleted chapter row queues: its own raw key, plus the canonical
 * Hitomi alias (manga identity normalized, chapter URL untouched) when the row still carries a
 * legacy Hitomi identity. A canonical Hitomi row and every non-Hitomi row queue only their own key.
 */
internal fun chapterDeletionKeys(sourceId: Long, mangaUrl: String, chapterUrl: String): List<String> {
    val raw = chapterTombstoneKey(sourceId, mangaUrl, chapterUrl)
    val (canonicalSourceId, canonicalUrl) = HitomiIdentity.normalizeIdentity(sourceId, mangaUrl)
    return if (canonicalSourceId == sourceId && canonicalUrl == mangaUrl) {
        listOf(raw)
    } else {
        listOf(raw, chapterTombstoneKey(canonicalSourceId, canonicalUrl, chapterUrl))
    }
}

/** [chapterDeletionKeys] for an encoded raw chapter key; an unreadable key stays as it is. */
internal fun chapterDeletionKeys(key: String): List<String> =
    chapterKeyOf(key)?.let { (sourceId, mangaUrl, chapterUrl) ->
        chapterDeletionKeys(sourceId, mangaUrl, chapterUrl)
    } ?: listOf(key)
// KUN <--

// KUN -->
/**
 * A manga deletion queued for the next SyncYomi v2 request: the server key plus, when this device
 * knows it, the time the row was last modified (Unix seconds). Ported from TachiyomiSY
 * (jobobby04/TachiyomiSY#1716).
 *
 * The entry is encoded into the set this fork already used, whose entries were bare keys; an entry
 * written by an older build therefore stays readable and is simply untimed. Nothing is re-derived
 * from the row: a queue that lost its entries would let a peer keep a manga this device deleted.
 */
internal data class PendingMangaDeletion(
    /** `<source id>|<manga url>`, the server's key. */
    val key: String,
    /** The row's own `lastModifiedAt`, or null when the device did not know it. */
    val atSeconds: Long?,
) {
    fun encode(): String = atSeconds?.takeIf { it > 0 }?.let { "$PENDING_MANGA_TIME_PREFIX$it$MANGA_KEY_SEPARATOR$key" } ?: key
}

/** Marks the timed form; a bare key always starts with its source id, so the two cannot collide. */
private const val PENDING_MANGA_TIME_PREFIX = '@'

/**
 * Reads one queued entry: the timed form this version writes, or the bare key an older build wrote.
 * Null when the value is neither, which is the only case in which an entry is not sent.
 */
internal fun parsePendingMangaDeletion(encoded: String): PendingMangaDeletion? {
    if (encoded.startsWith(PENDING_MANGA_TIME_PREFIX)) {
        val separator = encoded.indexOf(MANGA_KEY_SEPARATOR)
        if (separator <= 1 || separator == encoded.lastIndex) return null
        val at = encoded.substring(1, separator).toLongOrNull()?.takeIf { it > 0 } ?: return null
        // KUN -->
        val key = encoded.substring(separator + 1)
        val (source, url) = mangaKeyOf(key) ?: return null
        return PendingMangaDeletion(mangaTombstoneKey(source, url), at)
        // KUN <--
    }
    // KUN -->
    val (source, url) = mangaKeyOf(encoded) ?: return null
    return PendingMangaDeletion(mangaTombstoneKey(source, url), null)
    // KUN <--
}

/**
 * A chapter deletion queued for the next SyncYomi v2 request: the raw chapter key plus, when this
 * device knows it, the time the row was last modified (Unix seconds). An entry written by an older
 * build is a bare key and decodes as untimed.
 */
internal data class PendingChapterDeletion(
    /** `<source id>|<manga url>\u001f<chapter url>`, the server's raw key. */
    val key: String,
    /** The row's own `lastModifiedAt`, or null when the device did not know it. */
    val atSeconds: Long?,
) {
    fun encode(): String =
        atSeconds?.takeIf { it > 0 }?.let { "$PENDING_CHAPTER_TIME_PREFIX$it$MANGA_KEY_SEPARATOR$key" } ?: key
}

/** Marks the timed form; a bare key always starts with its source id, so the two cannot collide. */
private const val PENDING_CHAPTER_TIME_PREFIX = '@'

/**
 * Reads one queued chapter entry: the timed form this version writes, or the bare key an older
 * build wrote. Null when the value is not a chapter key, which is the only case in which an entry
 * is not sent. The key is kept raw: no Hitomi normalization happens on read.
 */
internal fun parsePendingChapterDeletion(encoded: String): PendingChapterDeletion? {
    if (encoded.startsWith(PENDING_CHAPTER_TIME_PREFIX)) {
        val separator = encoded.indexOf(MANGA_KEY_SEPARATOR)
        if (separator <= 1 || separator == encoded.lastIndex) return null
        val at = encoded.substring(1, separator).toLongOrNull()?.takeIf { it > 0 } ?: return null
        val key = encoded.substring(separator + 1)
        val chapter = chapterKeyOf(key) ?: return null
        return PendingChapterDeletion(
            key = chapterTombstoneKey(chapter.sourceId, chapter.mangaUrl, chapter.chapterUrl),
            atSeconds = at,
        )
    }
    val chapter = chapterKeyOf(encoded) ?: return null
    return PendingChapterDeletion(
        key = chapterTombstoneKey(chapter.sourceId, chapter.mangaUrl, chapter.chapterUrl),
        atSeconds = null,
    )
}

/**
 * A source category deletion queued for the next SyncYomi v2 request: the category's uid plus, when
 * this device knows it, the time it was deleted (Unix seconds). Ported from TachiyomiSY
 * (jobobby04/TachiyomiSY#1724). An entry written before the time existed is a bare uid and decodes
 * as untimed, so upgrading loses no queued deletion.
 */
internal data class PendingSourceCategoryDeletion(val uid: Long, val atSeconds: Long?) {

    fun encode(): String = if (atSeconds == null) "$uid" else "$uid$MANGA_KEY_SEPARATOR$atSeconds"

    companion object {
        fun decode(encoded: String): PendingSourceCategoryDeletion? {
            val parts = encoded.split(MANGA_KEY_SEPARATOR)
            if (parts.size > 2) return null
            return PendingSourceCategoryDeletion(
                uid = parts[0].toLongOrNull() ?: return null,
                atSeconds = parts.getOrNull(1)?.let { it.toLongOrNull() ?: return null },
            )
        }
    }
}

/**
 * A live local row observed by the per-sync tombstone sweep: its tombstone key and the row's own
 * `lastModifiedAt`. The sweep cancels a queued tombstone only when this time is strictly newer than
 * the tombstone's action time (see `SyncPreferences.cancelDeletedChaptersForNewerRows`), so a
 * deletion queued while the sweep still held a pre-deletion snapshot survives.
 */
internal data class LiveTombstoneKey(
    /** The raw tombstone key of the live row, before any Hitomi alias expansion. */
    val key: String,
    /** The row's own modification time (Unix seconds); 0 or less when it has none. */
    val lastModifiedAt: Long,
)
// KUN <--

// KUN -->
/**
 * Chapters missing from a complete remote chapter list. A SyncYomi v2 response carries each
 * manga's complete (remaining) chapter list, so a local chapter absent from it was tombstoned on
 * the server by another device.
 */
internal fun missingRemoteChapterUrls(
    localUrls: Collection<String>,
    remoteUrls: Collection<String>,
): Set<String> = localUrls.filterNotTo(mutableSetOf()) { it in remoteUrls }

/**
 * Drops the history rows a local removal reset (`read_at = NULL`, exported as `lastRead = 0`) from
 * a SyncYomi v2 upload, mutating the [mangas] in place.
 *
 * The removal travels as an explicit `history` tombstone instead. A `0` row would be merged into
 * the server's history as "not newer", so the live entry would win and come straight back; it is
 * not a statement of absence there either, because the server never deletes an entry the upload
 * simply leaves out.
 */
internal fun dropTombstonedHistory(mangas: List<BackupManga>) {
    mangas.forEach { manga ->
        if (manga.history.any { it.lastRead == 0L }) {
            manga.history = manga.history.filterNot { it.lastRead == 0L }
        }
    }
}
// KUN <--

// KUN -->
/**
 * Whether this upload has to carry the complete library: either the user asked for it once
 * ([forceFull]) or the service needs it ([serviceNeedsFullSync], i.e. first sync, server request,
 * or the daily safety net). Services without delta support always report `true`.
 */
internal fun shouldUploadFullLibrary(forceFull: Boolean, serviceNeedsFullSync: Boolean): Boolean =
    forceFull || serviceNeedsFullSync

/**
 * A force push sends every manga payload, so a disabled manga-payload section would otherwise
 * replace the server's copy with empty values. Copy the server's fields for the disabled sections
 * into new upload entries for [localManga]; enabled sections keep the local values. Neither
 * [localManga] nor [remoteManga] is mutated; the returned list is ready to upload.
 */
internal fun preserveForcePushSections(
    localManga: List<BackupManga>,
    remoteManga: List<BackupManga>,
    settings: SyncSettings,
): List<BackupManga> {
    // KUN -->
    // Coalesce duplicate remote Hitomi entries deterministically before matching, so duplicate
    // keys cannot collapse arbitrarily and every matching local entry gets the coalesced copy.
    val coalescedRemote = coalesceHitomiBackupMangas(remoteManga)
    val remoteByKey = coalescedRemote.associateBy { normalizedMangaKey(it.source, it.url) }
    // Normalize copies of the local entries so a canonical local entry and a legacy remote entry
    // converge on the canonical identity without touching the caller's snapshots.
    return localManga.map { original ->
        val local = original.copyForMutation()
        local.normalizeHitomiIdentity()
        val remote = remoteByKey[normalizedMangaKey(local.source, local.url)] ?: return@map local
        // KUN <--
        if (!settings.history) local.history = remote.history
        if (!settings.tracking) local.tracking = remote.tracking
        if (!settings.categories) local.categories = remote.categories
        if (!settings.customInfo) {
            local.customTitle = remote.customTitle
            local.customArtist = remote.customArtist
            local.customAuthor = remote.customAuthor
            local.customThumbnailUrl = remote.customThumbnailUrl
            local.customDescription = remote.customDescription
            local.customGenre = remote.customGenre
            local.customStatus = remote.customStatus
            // KNS -->
            local.customAltTitles = remote.customAltTitles
            local.customScore = remote.customScore
            // KNS <--
            // KUN -->
            // The marker travels with the values: the restore half must see the same "included"
            // state the server holds, not this device's disabled-section default.
            local.customInfoIncluded = remote.customInfoIncluded
            // KUN <--
        }
        local
    }
}

/**
 * Raises every manga, its chapters and (when [bumpCategories]) the categories to the forced sync
 * versions in a new upload backup. The input [backup] and its entries are never mutated. Only the
 * payload is changed: `SyncManager` bumps the database once the server accepts it, so an
 * interrupted run cannot leave epoch versions behind for an ordinary sync to upload with empty
 * disabled sections.
 *
 * Categories are left alone when their sync is disabled: the upload carries the server's copy
 * instead, and bumping it would make that copy win over the server's own version.
 */
internal fun applyForcePushVersions(
    backup: Backup,
    forceVersion: Long,
    forceModifiedAt: Long,
    forceFavoriteAt: Long,
    bumpCategories: Boolean,
): Backup {
    val mangaList = backup.backupManga.map { original ->
        val manga = original.copyForMutation()
        manga.version = maxOf(manga.version, forceVersion)
        manga.lastModifiedAt = maxOf(manga.lastModifiedAt, forceModifiedAt)
        manga.favoriteModifiedAt = maxOf(manga.favoriteModifiedAt ?: 0L, forceFavoriteAt)
        manga.chapters = original.chapters.map { originalChapter ->
            val chapter = originalChapter.copyForMutation()
            chapter.version = maxOf(chapter.version, forceVersion)
            chapter.lastModifiedAt = maxOf(chapter.lastModifiedAt, forceModifiedAt)
            chapter
        }
        manga
    }
    val categories = if (bumpCategories) {
        backup.backupCategories.map { original ->
            val category = original.copyForMutation()
            category.version = maxOf(category.version, forceVersion)
            category.lastModifiedAt = maxOf(category.lastModifiedAt, forceModifiedAt)
            category
        }
    } else {
        backup.backupCategories
    }
    return backup.copy(backupManga = mangaList, backupCategories = categories)
}

/**
 * Removes the manga-payload sections the user disabled from the restore half of a force push,
 * returning a new backup and leaving [backup] and its entries unchanged.
 *
 * The server's values for those sections were copied into the upload so the forced payloads would
 * not blank them, but they must not be written back locally either: `RestoreOptions` has no flag
 * for history, tracking or custom info, so the restorer would apply them anyway. Categories are
 * already gated by `RestoreOptions.categories`.
 */
internal fun clearDisabledSectionsForRestore(backup: Backup, settings: SyncSettings): Backup =
    backup.copy(
        backupManga = backup.backupManga.map { original ->
            val manga = original.copyForMutation()
            if (!settings.history) manga.history = emptyList()
            if (!settings.tracking) manga.tracking = emptyList()
            if (!settings.customInfo) {
                manga.customTitle = null
                manga.customArtist = null
                manga.customAuthor = null
                manga.customThumbnailUrl = null
                manga.customDescription = null
                manga.customGenre = null
                manga.customStatus = 0
                // KNS -->
                manga.customAltTitles = null
                manga.customScore = null
                // KNS <--
                // KUN -->
                // A cleared section must not look like an explicit "the user removed every
                // override" either, or a future restore-flag regression would clear the local file
                // entry.
                manga.customInfoIncluded = false
                // KUN <--
            }
            manga
        },
    )

/**
 * Whether a remote payload differs in the fields that feed the sync version trigger.
 *
 * `chapterFlags` and `notes` are newer payload fields: an older client omits them, so they decode
 * as `0`/empty. Treating those as a change would clear the local value just because the field was
 * never sent, so a default only counts when the remote payload is genuinely newer. Every non-default
 * value that differs is a real change.
 */
internal fun mangaPayloadFieldsDiffer(local: Manga, remote: BackupManga): Boolean {
    // The legacy `viewer` field is mode-only, so only compare it when the payload carried `viewer_flags`.
    val remoteViewerFlags = remote.viewer_flags
    if (remoteViewerFlags != null && remoteViewerFlags.toLong() != local.viewerFlags) {
        return true
    }

    val remoteIsNewer = remote.version > local.version ||
        (remote.version == local.version && remote.lastModifiedAt > local.lastModifiedAt)
    val chapterFlagsDiffer = remote.chapterFlags.toLong() != local.chapterFlags &&
        (remote.chapterFlags != 0 || remoteIsNewer)
    val notesDiffer = remote.notes != local.notes &&
        (remote.notes.isNotEmpty() || remoteIsNewer)
    return chapterFlagsDiffer || notesDiffer
}

/**
 * A pending force push can only resume on SyncYomi: the raised versions mean nothing to Drive,
 * WebDAV or a v1 SyncYomi server, which would treat them as ordinary local edits.
 */
internal fun resumesPendingForcePush(pendingForcePush: Boolean, isSyncYomi: Boolean): Boolean =
    pendingForcePush && isSyncYomi

/**
 * Whether a sync run may drop the queued history tombstones.
 *
 * Only a verdict does. [HistoryTombstoneDeliverability.UNKNOWN] means the capability probe for the
 * current host has not answered yet — a changed host, or a fresh install — and the run this decision
 * belongs to probes before it asks, so clearing on "not deliverable *yet*" would throw away a queue
 * that the same run may go on to deliver. The rows are reset, so nothing could reconstruct them and
 * the server would keep the entries.
 */
internal fun dropsStrandedHistoryTombstones(deliverability: HistoryTombstoneDeliverability): Boolean =
    deliverability == HistoryTombstoneDeliverability.UNDELIVERABLE

/**
 * Whether a force push that needs the server snapshot must stop instead of uploading. An
 * established server (a non-zero cursor or a recorded full sync) has sections to preserve, so a
 * 404/empty snapshot is a hard failure; a brand-new server has nothing to lose.
 */
internal fun forcePushMissingSnapshotIsFatal(
    needsSnapshot: Boolean,
    snapshotAvailable: Boolean,
    hadRemoteSync: Boolean,
): Boolean = needsSnapshot && !snapshotAvailable && hadRemoteSync

/**
 * Whether a failed force-push upload will never succeed by retrying the same request, so keeping
 * the resume marker would retry forever.
 *
 * Client errors are permanent (413 when the full upload exceeds the body limit, 400/401/403/422)
 * except a request timeout (408) and rate limiting (429), which are transient. Server errors,
 * timeouts and failures without a status are transient because the server may have committed.
 */
internal fun isPermanentForcePushFailure(status: Int?, permanent: Boolean): Boolean =
    permanent || (status != null && status in 400..499 && status != 408 && status != 429)
// KUN <--

// KNS -->
/** A category's name among its siblings; 0 = root (or a payload that does not carry the parent). */
internal fun BackupCategory.siblingNameKey(): String = "$parentUid\u0000${name.trim().lowercase()}"
// KNS <--

/**
 * Merges local and remote categories for a sync restore.
 *
 * In SyncYomi protocol v2, [remote] is a delta of changed/new categories (often empty when categories
 * did not change on the remote). An empty delta must preserve local categories rather than wiping them.
 * When remote has updates, they are merged by UID or normalized name, with any new remote categories appended.
 * Categories are deduplicated by normalized name to prevent cross-device UID drift from creating duplicate rows.
 */
internal fun mergeSyncCategories(
    local: List<BackupCategory>,
    remote: List<BackupCategory>,
    protocolV2: Boolean,
): List<BackupCategory> {
    return if (protocolV2) {
        if (remote.isEmpty()) {
            local
        } else {
            val remoteByUid = remote.filter { it.uid != 0L }.associateBy { it.uid }
            // KNS -->
            // Names are only unique among siblings: `Shounen / Reading` and `Josei / Reading` must not
            // collapse into one category, so the name fallback (which also converges same-named roots
            // created on two devices) is scoped to the parent.
            val remoteByName = remote.associateBy { it.siblingNameKey() }
            val updated = local.map { loc ->
                (if (loc.uid != 0L) remoteByUid[loc.uid] else null)
                    ?: remoteByName[loc.siblingNameKey()]
                    ?: loc
            }
            val existingUids = updated.map { it.uid }.toSet()
            val existingNames = updated.map { it.siblingNameKey() }.toSet()
            val brandNew = remote.filter {
                (it.uid == 0L || it.uid !in existingUids) && it.siblingNameKey() !in existingNames
            }
            (updated + brandNew)
                .distinctBy { it.siblingNameKey() }
                .sortedBy { it.order }
            // KNS <--
        }
    } else {
        remote.ifEmpty { local }
    }
}

/**
 * The local categories a category list no longer names, matched by uid or by name because local ids
 * and uids only agree by accident.
 *
 * [requireUploaded] is for a full v2 snapshot, the complete list of live categories: only a
 * category this run uploaded can have been deleted by the server, so one created locally after the
 * upload was built (never sent) stays. The v1 path compares against the remote list directly and
 * keeps its historical behaviour.
 */
internal fun categoriesMissingFromSnapshot(
    local: List<Category>,
    snapshot: List<BackupCategory>,
    uploaded: List<BackupCategory>,
    requireUploaded: Boolean,
): List<Category> {
    val snapshotUids = snapshot.mapTo(HashSet()) { it.uid }
    val snapshotNames = snapshot.mapTo(HashSet()) { it.name }
    val uploadedUids = if (requireUploaded) uploaded.mapTo(HashSet()) { it.uid } else emptySet()
    val uploadedNames = if (requireUploaded) uploaded.mapTo(HashSet()) { it.name } else emptySet()
    return local.filter { category ->
        category.uid !in snapshotUids &&
            category.name !in snapshotNames &&
            (!requireUploaded || category.uid in uploadedUids || category.name in uploadedNames)
    }
}
// KUN <--

// SY -->
// Ported from TachiyomiSY (jobobby04/TachiyomiSY#1679), keeping this fork's checks: the
// `completeChapterList` handling and the read/bookmark/page comparison of the chapters.
// KUN -->
internal class LocalMangaState(
    val manga: Manga,
    val chapters: List<Chapter>,
    val categoryOrders: Set<Long>,
    val lastReadByChapterUrl: Map<String, Long>,
)

internal fun needsRestore(
    local: LocalMangaState,
    remote: BackupManga,
    // A v2 response carries the manga's complete chapter list, so a local chapter that is missing
    // from it was deleted on another device.
    completeChapterList: Boolean = true,
): Boolean =
    local.manga.favorite != remote.favorite ||
        // These fields feed the version trigger, so an equal-version response that still differs
        // must be restored instead of being skipped as "up-to-date".
        mangaPayloadFieldsDiffer(local.manga, remote) ||
        chaptersDiffer(local.chapters, remote.chapters, completeChapterList) ||
        local.manga.version != remote.version ||
        // A v2 delta leaves the categories out when they did not change; an absent list is not a change.
        (remote.categories.isNotEmpty() && local.categoryOrders != remote.categories.toSet()) ||
        // A peer that read further must win even when nothing else about the entry moved.
        remote.history.any { it.lastRead > (local.lastReadByChapterUrl[it.url] ?: 0L) }

private fun chaptersDiffer(
    local: List<Chapter>,
    remote: List<BackupChapter>,
    completeChapterList: Boolean,
): Boolean {
    if (!completeChapterList && remote.isEmpty()) {
        return false
    }
    val localChapterMap = local.associateBy { it.url }
    val remoteChapterUrls = remote.mapTo(mutableSetOf()) { it.url }

    if (completeChapterList && missingRemoteChapterUrls(localChapterMap.keys, remoteChapterUrls).isNotEmpty()) {
        return true
    }

    for (remoteChapter in remote) {
        val localChapter = localChapterMap[remoteChapter.url]

        // If a matching remote chapter doesn't exist locally, or their states/versions differ
        if (localChapter == null ||
            localChapter.version != remoteChapter.version ||
            localChapter.read != remoteChapter.read ||
            localChapter.bookmark != remoteChapter.bookmark ||
            localChapter.lastPageRead.toLong() != remoteChapter.lastPageRead
        ) {
            return true
        }
    }

    return false
}
// KUN <--
// SY <--
