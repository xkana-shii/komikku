package komikun.hitomi

import tachiyomi.domain.backup.model.RestoredHistory
import tachiyomi.domain.backup.model.RestoredManga
import tachiyomi.domain.backup.model.RestoredMergedEntry
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.model.Track
import kotlin.time.Instant

/**
 * Coalesces duplicate Hitomi restore entries into one canonical record per normalized
 * `(source, canonical url)` identity, mirroring the backup payload coalescer.
 *
 * Duplicate legacy/canonical entries in one restore batch must not be applied sequentially: a
 * stale or empty duplicate later in the batch could prune the chapters/history the complete entry
 * just restored. Non-Hitomi entries pass through untouched and Hitomi language sources stay
 * distinct. `completeChapterList` marks a SyncYomi v2 answer whose chapter list is authoritative,
 * so a lower-authority stale duplicate cannot resurrect a chapter omitted by the winning entry.
 */
internal fun coalesceRestoredMangas(
    entries: List<RestoredManga>,
    completeChapterList: Boolean = false,
): List<RestoredManga> {
    if (entries.isEmpty()) return entries
    if (entries.none { HitomiIdentity.isHitomiSourceId(it.manga.source) }) return entries
    if (entries.size == 1) {
        val only = entries.single()
        val canonical = canonicalizeRestoredManga(only)
        return if (canonical === only) entries else listOf(canonical)
    }

    val result = ArrayList<RestoredManga>(entries.size)
    val slots = HashMap<Pair<Long, String>, Int>()
    var groups: HashMap<Pair<Long, String>, MutableList<RestoredManga>>? = null

    for (entry in entries) {
        val source = entry.manga.source
        if (!HitomiIdentity.isHitomiSourceId(source)) {
            result.add(entry)
            continue
        }
        val identity = HitomiIdentity.normalizeIdentity(source, entry.manga.url)
        val slot = slots[identity]
        if (slot == null) {
            slots[identity] = result.size
            result.add(entry)
        } else {
            val duplicateGroups = groups ?: HashMap<Pair<Long, String>, MutableList<RestoredManga>>().also {
                groups = it
            }
            duplicateGroups.getOrPut(identity) { mutableListOf(result[slot]) }.add(entry)
        }
    }

    if (groups != null) {
        for ((identity, group) in groups.orEmpty()) {
            val slot = slots.getValue(identity)
            result[slot] = mergeRestoredGroup(identity, group, completeChapterList)
        }
    }

    // A singleton canonical entry stays the same instance; a singleton legacy entry is a shallow
    // identity-normalized copy sharing its chapter/history lists, with no merge; a singleton with
    // internal duplicate children is folded into a new instance like the backup coalescer.
    val mergedIdentities = groups?.keys
    for (index in result.indices) {
        val entry = result[index]
        if (!HitomiIdentity.isHitomiSourceId(entry.manga.source)) continue
        val identity = HitomiIdentity.normalizeIdentity(entry.manga.source, entry.manga.url)
        if (mergedIdentities != null && identity in mergedIdentities) continue
        result[index] = canonicalizeRestoredManga(entry)
    }
    return result
}

/**
 * Canonicalizes a single Hitomi entry without cross-entry coalescing. A duplicate-free canonical
 * entry is returned as the same instance and a unique legacy one as a shallow identity-normalized
 * copy sharing its chapter/history lists; an entry carrying internal duplicates (chapters/history
 * /tracks/merged entries/category ids/scanlators) is folded into a new instance so no duplicate
 * child survives.
 */
private fun canonicalizeRestoredManga(entry: RestoredManga): RestoredManga {
    if (!HitomiIdentity.isHitomiSourceId(entry.manga.source)) return entry
    val (source, url) = HitomiIdentity.normalizeIdentity(entry.manga.source, entry.manga.url)
    val canonical = entry.manga.source == source && entry.manga.url == url
    if (!entry.hasInternalDuplicates()) {
        return if (canonical) entry else entry.copy(manga = entry.manga.copy(source = source, url = url))
    }
    return mergeRestoredGroup(Pair(source, url), listOf(entry), completeChapterList = false)
}

private fun <T> List<T>.hasDuplicateKeys(key: (T) -> Any?): Boolean {
    if (size < 2) return false
    val seen = HashSet<Any?>(size)
    return any { !seen.add(key(it)) }
}

private fun RestoredManga.hasInternalDuplicates(): Boolean =
    chapters.hasDuplicateKeys { it.url } ||
        history.hasDuplicateKeys { it.chapterUrl } ||
        tracks.hasDuplicateKeys { it.trackerId } ||
        mergedEntries.hasDuplicateKeys { HitomiIdentity.normalizeIdentity(it.mangaSourceId, it.mangaUrl) } ||
        categoryIds.orEmpty().hasDuplicateKeys { it } ||
        excludedScanlators.hasDuplicateKeys { it } ||
        // KNS -->
        includedLanguages.hasDuplicateKeys { it }
// KNS <--

private fun mergeRestoredGroup(
    identity: Pair<Long, String>,
    entries: List<RestoredManga>,
    completeChapterList: Boolean,
): RestoredManga {
    val (canonicalSource, canonicalUrl) = identity
    val winner = entries.reduce { best, candidate ->
        if (compareAuthority(candidate, best, canonicalSource, canonicalUrl) > 0) candidate else best
    }
    val winnerManga = winner.manga
    val tiedWithWinner = entries.filter {
        it.manga.version == winnerManga.version && it.manga.lastModifiedAt == winnerManga.lastModifiedAt
    }
    val chapterEntries = if (completeChapterList) tiedWithWinner else entries
    val library = mergeFavorite(entries, winnerManga)
    val settings = entries.filter { it.mergeSettings != null }
        .reduceOrNull { best, candidate ->
            if (compareAuthority(candidate, best, canonicalSource, canonicalUrl) > 0) candidate else best
        }
        ?.mergeSettings

    return winner.copy(
        manga = winnerManga.copy(
            source = canonicalSource,
            url = canonicalUrl,
            favorite = library.favorite,
            favoriteModifiedAt = library.favoriteModifiedAt,
            dateAdded = library.dateAdded,
        ),
        chapters = mergeChapters(chapterEntries.flatMap { it.chapters }),
        categoryIds = mergeCategoryIds(entries),
        history = mergeHistory(entries, canonicalSource, canonicalUrl),
        tracks = mergeTracks(entries, winner, canonicalSource, canonicalUrl),
        excludedScanlators = entries.flatMap { it.excludedScanlators }.distinct(),
        // KNS -->
        includedLanguages = entries.flatMap { it.includedLanguages }.distinct(),
        // KNS <--
        mergedEntries = mergeMergedEntries(entries, winner, canonicalSource, canonicalUrl),
        mergeSettings = settings,
    )
}

private fun mergeTracks(
    entries: List<RestoredManga>,
    winner: RestoredManga,
    canonicalSource: Long,
    canonicalUrl: String,
): List<Track> {
    val trackerIds = LinkedHashSet<Long>()
    entries.forEach { entry -> entry.tracks.forEach { trackerIds += it.trackerId } }
    return trackerIds.mapNotNull { trackerId ->
        val owners = entries.filter { entry -> entry.tracks.any { it.trackerId == trackerId } }
        val chosen = owners.firstOrNull { it === winner }
            ?: owners.reduce { best, candidate ->
                if (compareAuthority(candidate, best, canonicalSource, canonicalUrl) > 0) candidate else best
            }
        chosen.tracks.first { it.trackerId == trackerId }
    }
}

private fun mergeMergedEntries(
    entries: List<RestoredManga>,
    winner: RestoredManga,
    canonicalSource: Long,
    canonicalUrl: String,
): List<RestoredMergedEntry> {
    fun RestoredMergedEntry.identity(): Pair<Long, String> =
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
    a: RestoredManga,
    b: RestoredManga,
    canonicalSource: Long,
    canonicalUrl: String,
): Int {
    val aManga = a.manga
    val bManga = b.manga
    if (aManga.version != bManga.version) return aManga.version.compareTo(bManga.version)
    if (aManga.lastModifiedAt != bManga.lastModifiedAt) {
        return aManga.lastModifiedAt.compareTo(bManga.lastModifiedAt)
    }
    val aCanonical = aManga.source == canonicalSource && aManga.url == canonicalUrl
    val bCanonical = bManga.source == canonicalSource && bManga.url == canonicalUrl
    if (aCanonical != bCanonical) return if (aCanonical) 1 else -1
    return 0
}

private data class LibraryState(
    val favorite: Boolean,
    val favoriteModifiedAt: Long?,
    val dateAdded: Instant?,
)

private fun mergeFavorite(entries: List<RestoredManga>, winner: Manga): LibraryState {
    val latestFavoriteModifiedAt = entries.mapNotNull { it.manga.favoriteModifiedAt }.maxOrNull()
    val latestChange = entries.filter { it.manga.favoriteModifiedAt == latestFavoriteModifiedAt }
    val favorite = latestChange.any { it.manga.favorite }
    val favoriteModifiedAt = latestFavoriteModifiedAt
    val dateAdded = if (favorite) {
        val favoriteDates = entries
            .filter { it.manga.favorite }
            .mapNotNull { it.manga.dateAdded }
        val meaningful = favoriteDates
            .filter { it.toEpochMilliseconds() > 0L }
            .minOrNull()
        when {
            meaningful != null -> meaningful
            favoriteDates.any { it == Manga.UNKNOWN_FAVORITE_AT } -> Manga.UNKNOWN_FAVORITE_AT
            else -> winner.dateAdded
        }
    } else {
        winner.dateAdded
    }
    return LibraryState(favorite, favoriteModifiedAt, dateAdded)
}

private fun mergeChapters(chapters: List<Chapter>): List<Chapter> {
    val order = ArrayList<String>()
    val groups = HashMap<String, MutableList<Chapter>>()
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
        winner.copy(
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
    entries: List<RestoredManga>,
    canonicalSource: Long,
    canonicalUrl: String,
): List<RestoredHistory> {
    val groups = LinkedHashMap<String, MutableList<Pair<RestoredManga, RestoredHistory>>>()
    for (entry in entries) {
        for (history in entry.history) {
            groups.getOrPut(history.chapterUrl) { mutableListOf() }.add(entry to history)
        }
    }
    return groups.map { (url, copies) ->
        // The entry with the highest metadata authority owns the state for this url: a stale
        // duplicate must not override the winner's read or resurrect a tombstone it removed.
        val bestEntry = copies.map { it.first }.reduce { best, candidate ->
            if (compareAuthority(candidate, best, canonicalSource, canonicalUrl) > 0) candidate else best
        }
        val tied = copies
            .filter { compareAuthority(it.first, bestEntry, canonicalSource, canonicalUrl) == 0 }
            .map { it.second }
        val lastRead = tied.mapNotNull { it.readAt }.maxOrNull()
        val readDuration = tied
            .filter { it.readAt == lastRead }
            .maxOfOrNull { it.readDuration }
            ?: tied.maxOf { it.readDuration }
        RestoredHistory(url, lastRead, readDuration)
    }
}

private fun mergeCategoryIds(entries: List<RestoredManga>): List<Long>? {
    val assigned = entries.mapNotNull { it.categoryIds }
    return if (assigned.isEmpty()) null else assigned.flatten().distinct()
}
