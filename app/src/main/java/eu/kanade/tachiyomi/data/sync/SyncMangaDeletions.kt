package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.BackupManga
import komikun.hitomi.coalesceHitomiBackupMangas
import komikun.sync.StagedBackup
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.sync.repository.SyncRepository

/**
 * Only a full v2 snapshot may imply deletions: a delta omits unchanged entries, so absence there
 * means nothing. Library sync must be on, or the response is not a statement about the library.
 */
internal fun canApplySnapshotDeletions(
    full: Boolean,
    protocolV2: Boolean,
    libraryEntries: Boolean,
): Boolean = full && protocolV2 && libraryEntries

/**
 * Local library manga (favourites) that the server did not return in a full snapshot.
 *
 * [remoteManga] must be the whole snapshot, including `favorite = false` entries: a row the
 * server still knows as a non-favourite is NOT deleted. An empty snapshot returns nothing
 * (fail closed) because treating "server returned no manga" as "delete the whole library" is
 * the destructive case; this guard is deliberate and tested.
 *
 * [uploadedManga] is the local upload that this snapshot answers. A candidate must also be in it:
 * a favourite added (or first favourited) after the upload was built, or one the backup creator
 * omitted, was never sent to the server, so the server cannot have tombstoned it. Without this
 * check, a race between the upload and the post-round-trip database read would hard-delete a
 * manga the user just added.
 */
internal fun mangaIdsMissingFromFullSnapshot(
    localManga: List<Manga>,
    remoteManga: List<BackupManga>,
    uploadedManga: List<BackupManga>,
    fullSnapshot: Boolean,
): List<Long> {
    if (!fullSnapshot || remoteManga.isEmpty()) return emptyList()
    // KUN -->
    // Compare normalized identities so a legacy Hitomi URL/id on either side is still the same
    // manga; distinct Hitomi language source ids remain distinct.
    val remoteKeys = remoteManga.mapTo(HashSet()) { normalizedMangaKey(it.source, it.url) }
    val uploadedKeys = uploadedManga.mapTo(HashSet()) { normalizedMangaKey(it.source, it.url) }
    return mangaIdsMissingFromFullSnapshot(localManga, remoteKeys, uploadedKeys, fullSnapshot)
    // KUN <--
}

// KUN -->
/**
 * Key-set core of [mangaIdsMissingFromFullSnapshot]: the remote and uploaded sides arrive as
 * pre-reduced normalized keys, so a caller holding a staged backup can feed them through
 * [stagedMangaKeys] without materializing either entry list. The guards are the same: a
 * non-snapshot response or an empty remote snapshot (fail closed) deletes nothing, and a
 * candidate must be a favourite the upload carried.
 */
internal fun mangaIdsMissingFromFullSnapshot(
    localManga: List<Manga>,
    remoteKeys: Set<Pair<Long, String>>,
    uploadedKeys: Set<Pair<Long, String>>,
    fullSnapshot: Boolean,
): List<Long> {
    if (!fullSnapshot || remoteKeys.isEmpty()) return emptyList()
    return localManga
        .filter { manga ->
            val key = normalizedMangaKey(manga.source, manga.url)
            manga.favorite && key in uploadedKeys && key !in remoteKeys
        }
        .map { it.id }
}

/**
 * The normalized `(source, url)` identity of every entry of a staged backup, streamed one entry
 * at a time: the entry list is never held, so a whole-library backup reduces to its key set in
 * bounded memory.
 */
internal fun stagedMangaKeys(staged: StagedBackup): Set<Pair<Long, String>> {
    val keys = HashSet<Pair<Long, String>>()
    staged.readEntries { entry -> keys += normalizedMangaKey(entry.source, entry.url) }
    return keys
}
// KUN <--

/**
 * Whether a response's history sections may be read as complete, so an entry missing from a manga's
 * list was removed elsewhere. Only a full v2 response can say that: a delta omits the entries that
 * did not change.
 *
 * Both sections that feed the comparison have to be enabled. History sync must be on, or this device
 * never uploaded the rows the server's list would be compared against; library sync must be on too,
 * because a disabled library uploads no manga at all, so the response's history sections answer for
 * rows this device never sent.
 */
internal fun canApplySnapshotHistoryPrune(
    full: Boolean,
    protocolV2: Boolean,
    libraryEntries: Boolean,
    historyEntries: Boolean,
): Boolean = full && protocolV2 && libraryEntries && historyEntries

/**
 * Whether this run's upload of a manga outranked the server's copy of it, using the same
 * version-first rule the merge and the restore decision use: a higher version wins and an equal
 * version is broken by `lastModifiedAt`, with the upload keeping the tie.
 *
 * Only the history prune consults this. Since SyncYomi 1.7.3 a history entry is its own item, so the
 * manga's version no longer governs history at all; on 1.3-1.7.2 history still rides inside the manga
 * payload and the version merge can discard the uploaded section. The client cannot tell the two
 * apart, so this is the safety gate for the old shape: when the upload lost, the response's list is
 * the server's own copy and says nothing about local reads. It only ever skips a prune.
 */
internal fun uploadedMangaWonMerge(uploaded: BackupManga, remote: BackupManga): Boolean =
    uploaded.version > remote.version ||
        (uploaded.version == remote.version && uploaded.lastModifiedAt >= remote.lastModifiedAt)

/**
 * Local history rows of [remoteManga] that the full snapshot no longer lists.
 *
 * Only a manga the response carries is considered: its absence from the response as a whole says
 * nothing about history, and the manga absence check owns that case. Only a manga this run uploaded
 * counts as well: a manga read without being added to the library is never uploaded, so the server's
 * list for it is not a statement about the local reads either, and one whose upload lost the version
 * merge answers for the server's copy rather than ours ([uploadedMangaWonMerge]). An entry of such a
 * manga whose chapter url is missing from its history list was removed by another device.
 *
 * A row read at or after [syncStart] (epoch seconds) survives: it was read during this sync, may be
 * missing from the upload the server answered, and is therefore not a deletion. Rows without a read
 * date are already removed locally and are not candidates again.
 */
internal suspend fun historyIdsMissingFromFullSnapshot(
    full: Boolean,
    protocolV2: Boolean,
    libraryEntries: Boolean,
    historySyncEnabled: Boolean,
    syncStart: Long,
    remoteManga: List<BackupManga>,
    uploadedManga: List<BackupManga>,
    syncRepository: SyncRepository,
    historyRepository: HistoryRepository,
    // KUN -->
    // SyncManager already coalesced both lists (the remote answer and the upload snapshot), so
    // the large full-library coalescing pass is skipped there; direct callers/tests still get
    // coalescing from the default.
    entriesAlreadyCoalesced: Boolean = false,
    // KUN <--
): List<Long> {
    if (!canApplySnapshotHistoryPrune(full, protocolV2, libraryEntries, historySyncEnabled)) return emptyList()
    if (remoteManga.isEmpty()) return emptyList()
    // KUN -->
    // Grouping (not associateBy) keeps every duplicate: a stale duplicate must not hide history
    // URLs carried by another entry of the same identity, and the upload comparison needs the
    // strongest copy on each side.
    val remoteEntries = if (entriesAlreadyCoalesced) remoteManga else coalesceHitomiBackupMangas(remoteManga)
    val uploadedEntries = if (entriesAlreadyCoalesced) uploadedManga else coalesceHitomiBackupMangas(uploadedManga)
    val remoteByKey = remoteEntries.groupBy { normalizedMangaKey(it.source, it.url) }
    val uploadedByKey = uploadedEntries.groupBy { normalizedMangaKey(it.source, it.url) }
    // KUN <--
    // `read_at` is stored in epoch millis, the sync epoch in seconds.
    val syncStartMillis = syncStart * 1000

    val remoteUrlsByMangaId = syncRepository.getAllManga().mapNotNull { manga ->
        // KUN -->
        val key = normalizedMangaKey(manga.source, manga.url)
        val remoteEntries = remoteByKey[key] ?: return@mapNotNull null
        val uploadedEntries = uploadedByKey[key] ?: return@mapNotNull null
        val remote = remoteEntries.maxWith(
            compareBy<BackupManga>({ it.version }, { it.lastModifiedAt }),
        )
        val uploaded = uploadedEntries.maxWith(
            compareBy<BackupManga>({ it.version }, { it.lastModifiedAt }),
        )
        if (!uploadedMangaWonMerge(uploaded, remote)) return@mapNotNull null
        val remoteUrls = HashSet<String>()
        remoteEntries.forEach { entry -> entry.history.mapTo(remoteUrls) { it.url } }
        manga.id to remoteUrls
        // KUN <--
    }.toMap()
    if (remoteUrlsByMangaId.isEmpty()) return emptyList()

    return historyRepository.getHistoryChapterEntriesByMangaIds(remoteUrlsByMangaId.keys.toList())
        .mapNotNull { entry ->
            val readAt = entry.readAt ?: return@mapNotNull null
            if (readAt.toEpochMilliseconds() >= syncStartMillis) return@mapNotNull null
            val remoteUrls = remoteUrlsByMangaId[entry.mangaId] ?: return@mapNotNull null
            entry.historyId.takeIf { entry.chapterUrl !in remoteUrls }
        }
        .distinct()
}

// KUN -->
/**
 * Streaming counterpart of [historyIdsMissingFromFullSnapshot] for staged backups, with the same
 * semantics as the list overload called the way SyncManager calls it (both sides already
 * coalesced). The staged files are scanned in bounded passes and no `BackupManga` graph is ever
 * held. The retained memory is compact and bounded by the local library: per-key strongest
 * `(version, lastModifiedAt)` authority pairs — only for keys this device knows, since a key
 * outside the local library can never reach the comparison — and, collected in a second remote
 * scan once the winners are known, the remote history URL union for the keys the upload won.
 */
internal suspend fun historyIdsMissingFromFullSnapshot(
    full: Boolean,
    protocolV2: Boolean,
    libraryEntries: Boolean,
    historySyncEnabled: Boolean,
    syncStart: Long,
    remote: StagedBackup,
    uploaded: StagedBackup,
    syncRepository: SyncRepository,
    historyRepository: HistoryRepository,
): List<Long> {
    if (!canApplySnapshotHistoryPrune(full, protocolV2, libraryEntries, historySyncEnabled)) return emptyList()
    if (remote.entryCount == 0) return emptyList()

    // `read_at` is stored in epoch millis, the sync epoch in seconds.
    val syncStartMillis = syncStart * 1000

    // The local library is read once, like the list overload; its keys bound every map below.
    val localManga = syncRepository.getAllManga()
    val localKeys = localManga.mapTo(HashSet()) { normalizedMangaKey(it.source, it.url) }
    if (localKeys.isEmpty()) return emptyList()

    // Pass 1 and 2: the strongest entry per key on each side.
    val uploadedAuthority = strongestAuthorityBy(uploaded, localKeys)
    val remoteAuthority = strongestAuthorityBy(remote, localKeys)

    // The merge gate, per key: the upload must have carried it and won the version comparison.
    val wonKeys = localKeys.filterTo(HashSet()) { key ->
        val up = uploadedAuthority[key] ?: return@filterTo false
        val rm = remoteAuthority[key] ?: return@filterTo false
        uploadedAuthorityWonMerge(up, rm)
    }
    if (wonKeys.isEmpty()) return emptyList()

    // Pass 3: the remote history URL union, only for the keys the upload won.
    val remoteUrlsByKey = wonKeys.associateWith { HashSet<String>() }
    remote.entries().collect { entry ->
        val key = normalizedMangaKey(entry.source, entry.url)
        val remoteUrls = remoteUrlsByKey[key] ?: return@collect
        entry.history.mapTo(remoteUrls) { it.url }
    }

    val remoteUrlsByMangaId = LinkedHashMap<Long, Set<String>>()
    localManga.forEach { manga ->
        val key = normalizedMangaKey(manga.source, manga.url)
        remoteUrlsByKey[key]?.let { remoteUrlsByMangaId[manga.id] = it }
    }

    return historyRepository.getHistoryChapterEntriesByMangaIds(remoteUrlsByMangaId.keys.toList())
        .mapNotNull { entry ->
            val readAt = entry.readAt ?: return@mapNotNull null
            if (readAt.toEpochMilliseconds() >= syncStartMillis) return@mapNotNull null
            val remoteUrls = remoteUrlsByMangaId[entry.mangaId] ?: return@mapNotNull null
            entry.historyId.takeIf { entry.chapterUrl !in remoteUrls }
        }
        .distinct()
}

/**
 * The strongest `(version, lastModifiedAt)` per normalized key of [staged], keeping only entries
 * whose key is in [keepKeys]. Mirrors the `maxWith(compareBy(version, lastModifiedAt))` the list
 * overload picks, without holding any entry: [keepKeys] bounds the map by the local library.
 */
private suspend fun strongestAuthorityBy(
    staged: StagedBackup,
    keepKeys: Set<Pair<Long, String>>,
): Map<Pair<Long, String>, Pair<Long, Long>> {
    val strongest = HashMap<Pair<Long, String>, Pair<Long, Long>>()
    staged.entries().collect { entry ->
        val key = normalizedMangaKey(entry.source, entry.url)
        if (key !in keepKeys) return@collect
        val authority = entry.version to entry.lastModifiedAt
        val current = strongest[key]
        if (current == null || strongerAuthority(authority, current)) strongest[key] = authority
    }
    return strongest
}

/** Whether authority [a] outranks [b] under the version-first rule `maxWith` applies. */
private fun strongerAuthority(a: Pair<Long, Long>, b: Pair<Long, Long>): Boolean =
    a.first > b.first || (a.first == b.first && a.second > b.second)

/**
 * [uploadedMangaWonMerge] over the two fields it reads, as precomputed `(version,
 * lastModifiedAt)` authority pairs, so the streaming prune gates on the same rule without
 * holding a `BackupManga`.
 */
private fun uploadedAuthorityWonMerge(uploaded: Pair<Long, Long>, remote: Pair<Long, Long>): Boolean =
    uploaded.first > remote.first ||
        (uploaded.first == remote.first && uploaded.second >= remote.second)
// KUN <--
