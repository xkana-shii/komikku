package komikun.hitomi

import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergeSettings
import eu.kanade.tachiyomi.data.backup.models.BackupMergedEntry
import eu.kanade.tachiyomi.data.backup.models.BackupTracking

/**
 * Coalesces duplicate Hitomi entries in a backup or sync payload into one canonical record per
 * normalized `(source, canonical url)` identity.
 *
 * Two encodings of the same Hitomi gallery (the old in-app source id or a legacy gallery URL and
 * the canonical delegated identity) name the same library entry. Left as two records, a stale or
 * empty duplicate can overwrite live chapters, history or library state. Non-Hitomi entries are
 * never coalesced and pass through untouched; different Hitomi language source ids remain
 * separate identities. The input list and its objects are never mutated: Hitomi results are new
 * instances, and the output keeps the first occurrence order.
 */
internal fun coalesceHitomiBackupMangas(
    mangas: List<BackupManga>,
    completeChapterList: Boolean = false,
): List<BackupManga> {
    val result = ArrayList<BackupManga>(mangas.size)
    val slots = HashMap<Pair<Long, String>, Int>()
    val groups = HashMap<Pair<Long, String>, MutableList<BackupManga>>()

    for (manga in mangas) {
        if (!HitomiIdentity.isHitomiSourceId(manga.source)) {
            result.add(manga)
            continue
        }
        val identity = HitomiIdentity.normalizeIdentity(manga.source, manga.url)
        val slot = slots[identity]
        if (slot == null) {
            slots[identity] = result.size
            // Always replaced by the merged canonical copy below.
            result.add(manga)
            groups[identity] = mutableListOf(manga)
        } else {
            groups.getValue(identity).add(manga)
        }
    }

    for ((identity, entries) in groups) {
        val slot = slots.getValue(identity)
        result[slot] = mergeHitomiGroup(identity, entries, completeChapterList)
    }
    return result
}

/**
 * Counts how many Hitomi identities [coalesceHitomiBackupMangas] will collapse away: an entry whose
 * normalized `(source, canonical url)` identity an earlier Hitomi entry already claimed. Non-Hitomi
 * entries and different Hitomi language source ids are never duplicates. Used to size restore
 * progress before any chunk is restored, without materializing the entries.
 */
internal fun countHitomiDuplicateIdentities(identities: Iterable<Pair<Long, String>>): Int {
    val seen = HashSet<Pair<Long, String>>()
    var duplicates = 0
    identities.forEach { (source, url) ->
        if (!HitomiIdentity.isHitomiSourceId(source)) return@forEach
        if (!seen.add(HitomiIdentity.normalizeIdentity(source, url))) duplicates++
    }
    return duplicates
}

private fun mergeHitomiGroup(
    identity: Pair<Long, String>,
    entries: List<BackupManga>,
    completeChapterList: Boolean,
): BackupManga {
    val (canonicalSource, canonicalUrl) = identity
    val winner = entries.reduce { best, candidate ->
        if (compareAuthority(candidate, best, canonicalSource, canonicalUrl) > 0) candidate else best
    }
    val library = mergeLibraryState(entries, winner)
    // For an authoritative complete chapter list, only entries tied with the winner may contribute
    // chapters: a lower-authority stale duplicate's extra chapters are tombstones on the server and
    // must not be resurrected when the payload is coalesced before the restore.
    val chapterEntries = if (completeChapterList) {
        entries.filter { it.version == winner.version && it.lastModifiedAt == winner.lastModifiedAt }
    } else {
        entries
    }
    val settings = entries.filter { it.mergeSettings != null }
        .reduceOrNull { best, candidate ->
            if (compareAuthority(candidate, best, canonicalSource, canonicalUrl) > 0) candidate else best
        }
        ?.mergeSettings
    return winner.mergedCopy(
        source = canonicalSource,
        url = canonicalUrl,
        chapters = mergeChapters(chapterEntries.flatMap { it.chapters }),
        history = mergeHistory(entries, canonicalSource, canonicalUrl),
        categories = entries.flatMap { it.categories }.distinct(),
        tracking = mergeTracking(entries, winner, canonicalSource, canonicalUrl),
        excludedScanlators = entries.flatMap { it.excludedScanlators }.distinct(),
        mergedEntries = mergeMergedEntries(entries, winner, canonicalSource, canonicalUrl),
        mergeSettings = settings,
        favorite = library.favorite,
        favoriteModifiedAt = library.favoriteModifiedAt,
        dateAdded = library.dateAdded,
    )
}

private fun mergeTracking(
    entries: List<BackupManga>,
    winner: BackupManga,
    canonicalSource: Long,
    canonicalUrl: String,
): List<BackupTracking> {
    val ids = LinkedHashSet<Int>()
    entries.forEach { entry -> entry.tracking.forEach { ids += it.syncId } }
    return ids.mapNotNull { trackerId ->
        val owners = entries.filter { entry -> entry.tracking.any { it.syncId == trackerId } }
        val chosen = owners.firstOrNull { it === winner }
            ?: owners.reduce { best, candidate ->
                if (compareAuthority(candidate, best, canonicalSource, canonicalUrl) > 0) candidate else best
            }
        chosen.tracking.first { it.syncId == trackerId }
    }
}

private fun mergeMergedEntries(
    entries: List<BackupManga>,
    winner: BackupManga,
    canonicalSource: Long,
    canonicalUrl: String,
): List<BackupMergedEntry> {
    fun BackupMergedEntry.identity(): Pair<Long, String> =
        HitomiIdentity.normalizeIdentity(mangaSourceId, mangaUrl)
    val identities = LinkedHashSet<Pair<Long, String>>()
    entries.forEach { entry -> entry.mergedEntries.forEach { identities += it.identity() } }
    return identities.mapNotNull { identity ->
        val owners = entries.filter { entry -> entry.mergedEntries.any { it.identity() == identity } }
        val chosen = owners.firstOrNull { it === winner }
            ?: owners.reduce { best, candidate ->
                if (compareAuthority(candidate, best, canonicalSource, canonicalUrl) > 0) candidate else best
            }
        chosen.mergedEntries.first { it.identity() == identity }
    }
}

private fun compareAuthority(
    a: BackupManga,
    b: BackupManga,
    canonicalSource: Long,
    canonicalUrl: String,
): Int {
    if (a.version != b.version) return a.version.compareTo(b.version)
    if (a.lastModifiedAt != b.lastModifiedAt) return a.lastModifiedAt.compareTo(b.lastModifiedAt)
    val aCanonical = a.source == canonicalSource && a.url == canonicalUrl
    val bCanonical = b.source == canonicalSource && b.url == canonicalUrl
    if (aCanonical != bCanonical) return if (aCanonical) 1 else -1
    return 0
}

private data class BackupLibraryState(
    val favorite: Boolean,
    val favoriteModifiedAt: Long?,
    val dateAdded: Long,
)

private fun mergeLibraryState(entries: List<BackupManga>, winner: BackupManga): BackupLibraryState {
    // A favorite change with a later timestamp wins; a tie (equal timestamps or both absent)
    // preserves favorite so a stale duplicate can never unfavorite the live entry.
    val latestFavoriteModifiedAt = entries.mapNotNull { it.favoriteModifiedAt }.maxOrNull()
    val latestChange = entries.filter { it.favoriteModifiedAt == latestFavoriteModifiedAt }
    val favorite = latestChange.any { it.favorite }
    val favoriteModifiedAt = latestFavoriteModifiedAt
    val dateAdded = if (favorite) {
        val favoriteDates = entries
            .filter { it.favorite }
            .map { it.dateAdded }
        val meaningful = favoriteDates.filter { it > 0L }.minOrNull()
        when {
            meaningful != null -> meaningful
            favoriteDates.any { it == 0L } -> 0L
            else -> winner.dateAdded
        }
    } else {
        winner.dateAdded
    }
    return BackupLibraryState(favorite, favoriteModifiedAt, dateAdded)
}

private fun mergeChapters(chapters: List<BackupChapter>): List<BackupChapter> {
    val order = ArrayList<String>()
    val groups = HashMap<String, MutableList<BackupChapter>>()
    for (chapter in chapters) {
        val group = groups[chapter.url]
        if (group == null) {
            order.add(chapter.url)
            groups[chapter.url] = mutableListOf(chapter)
        } else {
            group.add(chapter)
        }
    }
    return order.map { url ->
        val copies = groups.getValue(url)
        val winner = copies.reduce { best, candidate ->
            when {
                candidate.version != best.version -> if (candidate.version > best.version) candidate else best
                candidate.lastModifiedAt != best.lastModifiedAt ->
                    if (candidate.lastModifiedAt > best.lastModifiedAt) candidate else best
                else -> best
            }
        }
        winner.copyForMerge(
            url = url,
            read = copies.any { it.read },
            bookmark = copies.any { it.bookmark },
            lastPageRead = copies.maxOf { it.lastPageRead },
            version = copies.maxOf { it.version },
            lastModifiedAt = copies.maxOf { it.lastModifiedAt },
        )
    }
}

private fun mergeHistory(
    entries: List<BackupManga>,
    canonicalSource: Long,
    canonicalUrl: String,
): List<BackupHistory> {
    val order = ArrayList<String>()
    val groups = HashMap<String, MutableList<Pair<BackupManga, BackupHistory>>>()
    for (entry in entries) {
        for (history in entry.history) {
            val group = groups[history.url]
            if (group == null) {
                order.add(history.url)
                groups[history.url] = mutableListOf(entry to history)
            } else {
                group.add(entry to history)
            }
        }
    }
    return order.map { url ->
        val copies = groups.getValue(url)
        // The entry with the highest metadata authority owns the history state for this url: a
        // higher-authority tombstone must suppress a lower-authority live read.
        val bestEntry = copies.map { it.first }.reduce { best, candidate ->
            if (compareAuthority(candidate, best, canonicalSource, canonicalUrl) > 0) candidate else best
        }
        val tied = copies
            .filter { compareAuthority(it.first, bestEntry, canonicalSource, canonicalUrl) == 0 }
            .map { it.second }
        // Among tied entries a live read beats a tombstone; all tombstones stay tombstones (0).
        val lastRead = tied.maxOf { it.lastRead }
        // Duration belongs to the winning read only; a stale tombstone copy must not lend its
        // duration to a live entry. On tied tombstones prefer the larger duration.
        val readDuration = tied
            .filter { it.lastRead == lastRead }
            .maxOf { it.readDuration }
        BackupHistory(url = url, lastRead = lastRead, readDuration = readDuration)
    }
}

private fun BackupChapter.copyForMerge(
    url: String,
    read: Boolean,
    bookmark: Boolean,
    lastPageRead: Long,
    version: Long,
    lastModifiedAt: Long,
): BackupChapter = BackupChapter(
    url = url,
    name = name,
    scanlator = scanlator,
    read = read,
    bookmark = bookmark,
    lastPageRead = lastPageRead,
    dateFetch = dateFetch,
    dateUpload = dateUpload,
    chapterNumber = chapterNumber,
    sourceOrder = sourceOrder,
    lastModifiedAt = lastModifiedAt,
    version = version,
    memo = memo.copyOf(),
    volume = volume,
    number = number,
    scanlators = scanlators.toList(),
    language = language,
    contentAccess = contentAccess,
    note = note,
    unlockAt = unlockAt,
    thumbnailUrl = thumbnailUrl,
    thumbnailAspectRatio = thumbnailAspectRatio,
    views = views,
    likes = likes,
    hasMusic = hasMusic,
)

private fun BackupManga.mergedCopy(
    source: Long,
    url: String,
    chapters: List<BackupChapter>,
    history: List<BackupHistory>,
    categories: List<Long>,
    tracking: List<BackupTracking>,
    excludedScanlators: List<String>,
    mergedEntries: List<BackupMergedEntry>,
    mergeSettings: BackupMergeSettings?,
    favorite: Boolean,
    favoriteModifiedAt: Long?,
    dateAdded: Long,
): BackupManga = BackupManga(
    source = source,
    url = url,
    title = title,
    artist = artist,
    author = author,
    description = description,
    genre = genre.toList(),
    status = status,
    thumbnailUrl = thumbnailUrl,
    dateAdded = dateAdded,
    viewer = viewer,
    chapters = chapters,
    categories = categories,
    tracking = tracking.toList(),
    favorite = favorite,
    chapterFlags = chapterFlags,
    viewer_flags = viewer_flags,
    history = history,
    updateStrategy = updateStrategy,
    lastModifiedAt = lastModifiedAt,
    favoriteModifiedAt = favoriteModifiedAt,
    excludedScanlators = excludedScanlators.toList(),
    version = version,
    notes = notes,
    initialized = initialized,
    memo = memo.copyOf(),
    nextUpdate = nextUpdate,
    altTitles = altTitles.toList(),
    banner = banner,
    language = language,
    contentRating = contentRating,
    score = score,
    readingMode = readingMode,
    votes = votes,
    originalLanguage = originalLanguage,
    externalLinks = externalLinks.toList(),
    trackers = trackers.toMap(),
    views = views,
    likes = likes,
    followers = followers,
    extraInfo = extraInfo.toList(),
    mergedEntries = mergedEntries.toList(),
    flatMetadata = flatMetadata,
    customStatus = customStatus,
    customThumbnailUrl = customThumbnailUrl,
    mergeSettings = mergeSettings,
    customTitle = customTitle,
    customArtist = customArtist,
    customAuthor = customAuthor,
    customDescription = customDescription,
    customGenre = customGenre?.toList(),
    customInfoIncluded = customInfoIncluded,
    mergedMangaReferencesIncluded = mergedMangaReferencesIncluded,
)
