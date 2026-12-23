package tachiyomi.data.sync

import app.cash.sqldelight.async.coroutines.awaitAsList
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import komikun.hitomi.HitomiIdentity
import komikun.sync.LiveMangaTombstoneRow
import komikun.sync.TombstoneIdentity
import tachiyomi.data.Database
import tachiyomi.data.manga.MangaMapper
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.sync.repository.SyncRepository

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class SyncRepositoryImpl(
    private val database: Database,
) : SyncRepository {

    override suspend fun resetSyncing() {
        database.transaction {
            database.mangaQueries.resetIsSyncing()
            database.chapterQueries.resetIsSyncing()
            database.categoryQueries.resetIsSyncing()
            database.source_categoryQueries.resetIsSyncing()
        }
    }

    override suspend fun getMangasToSync(removedSince: Long): List<Manga> {
        return database.mangaQueries
            .getMangasToSync(removedSince, MangaMapper::mapManga)
            .awaitAsList()
    }

    override suspend fun getAllManga(): List<Manga> {
        return database.mangaQueries
            .getAllManga(MangaMapper::mapManga)
            .awaitAsList()
    }

    override suspend fun getMangasModifiedSince(since: Long): List<Manga> {
        return database.mangaQueries
            .getMangasModifiedSince(since, MangaMapper::mapManga)
            .awaitAsList()
    }

    // KUN -->
    override suspend fun markForForcePush(version: Long, lastModifiedAt: Long, bumpCategories: Boolean) {
        database.transaction {
            database.mangaQueries.forcePushVersions(version, lastModifiedAt)
            database.chapterQueries.forcePushVersions(version, lastModifiedAt)
            if (bumpCategories) {
                database.categoryQueries.forcePushVersions(version, lastModifiedAt)
            }
        }
    }
    // KUN <--

    // KUN -->
    override suspend fun deleteManga(mangaId: Long) {
        database.mangaQueries.deleteById(mangaId)
    }

    override suspend fun getMangaTombstoneCandidates(
        identities: Collection<TombstoneIdentity>,
    ): List<LiveMangaTombstoneRow> {
        if (identities.isEmpty()) return emptyList()
        val normalized = identities.mapTo(HashSet()) {
            HitomiIdentity.normalizeIdentity(it.sourceId, it.url)
        }
        val rows = LinkedHashMap<Long, LiveMangaTombstoneRow>()
        fun collect(row: LiveMangaTombstoneRow) {
            // Verify the exact normalized identity in Kotlin: a paged source scan and batched URL
            // lookups can include rows for another source/URL, and only a real identity match may
            // cancel a tombstone.
            if (HitomiIdentity.normalizeIdentity(row.sourceId, row.url) in normalized) {
                rows.putIfAbsent(row.id, row)
            }
        }

        val hitomiSources = LinkedHashSet<Long>()
        normalized.forEach { (sourceId, _) ->
            if (HitomiIdentity.isHitomiSourceId(sourceId)) {
                hitomiSources += sourceId
                if (sourceId == HitomiIdentity.SOURCE_IDS.first()) {
                    hitomiSources += HitomiIdentity.OLD_SOURCE_ID
                }
            }
        }
        if (hitomiSources.isNotEmpty()) {
            // Keyset-paged lightweight scan per candidate Hitomi source: each page query seeks
            // (source_id, id) and returns at most one page with no temp sort. Pages are merged by
            // id in Kotlin, so memory stays bounded to `sources * page size` and the global id
            // keyset advances without skipping or repeating rows.
            var afterId = 0L
            var activeSources = hitomiSources.sorted()
            while (activeSources.isNotEmpty()) {
                val returnedBySource = LinkedHashMap<Long, List<LiveMangaTombstoneRow>>(activeSources.size)
                val candidates = ArrayList<LiveMangaTombstoneRow>()
                for (sourceId in activeSources) {
                    val rows = database.mangaQueries.getMangaTombstoneCandidatePage(
                        sourceId = sourceId,
                        afterId = afterId,
                        limit = MAX_TOMBSTONE_BOUND_IDS.toLong(),
                        mapper = { id, rowSourceId, remoteUrl, lastModifiedAt ->
                            LiveMangaTombstoneRow(id, rowSourceId, remoteUrl, lastModifiedAt)
                        },
                    ).awaitAsList()
                    returnedBySource[sourceId] = rows
                    candidates.addAll(rows)
                }
                if (candidates.isEmpty()) break
                candidates.sortBy { it.id }
                val pageSize = minOf(candidates.size, MAX_TOMBSTONE_BOUND_IDS)
                val page = candidates.subList(0, pageSize)
                page.forEach(::collect)
                if (pageSize < MAX_TOMBSTONE_BOUND_IDS) break
                afterId = page.last().id
                // A source whose query filled a whole page may have more rows past it; one that
                // returned fewer rows is exhausted once its last row is at or before the page.
                activeSources = activeSources.filter { sourceId ->
                    val rows = returnedBySource.getValue(sourceId)
                    rows.size.toLong() == MAX_TOMBSTONE_BOUND_IDS.toLong() ||
                        (rows.lastOrNull()?.id ?: -1L) > afterId
                }
            }
        }

        val nonHitomiUrlsBySource = HashMap<Long, MutableSet<String>>()
        normalized.forEach { (sourceId, url) ->
            if (!HitomiIdentity.isHitomiSourceId(sourceId)) {
                nonHitomiUrlsBySource.getOrPut(sourceId) { mutableSetOf() } += url
            }
        }
        for ((sourceId, urls) in nonHitomiUrlsBySource) {
            // Exact non-Hitomi identities use the UNIQUE(source_id, remote_url) index, batched
            // into bounded URL chunks instead of a source x URL cross-product.
            for (urlChunk in urls.chunked(MAX_TOMBSTONE_BOUND_IDS)) {
                database.mangaQueries.getMangaTombstoneCandidatesBySourceAndUrl(
                    sourceId = sourceId,
                    urls = urlChunk,
                    mapper = { id, rowSourceId, remoteUrl, lastModifiedAt ->
                        LiveMangaTombstoneRow(id, rowSourceId, remoteUrl, lastModifiedAt)
                    },
                ).awaitAsList().forEach(::collect)
            }
        }
        return rows.values.toList()
    }
    // KUN <--

    // KUN -->
    internal companion object {
        /** Bind ids per statement and page size: SQLite allows 999 variables before Android 11. */
        const val MAX_TOMBSTONE_BOUND_IDS = 400
    }
    // KUN <--
}
