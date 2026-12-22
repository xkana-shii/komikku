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
            // One keyset-paged lightweight scan under the candidate Hitomi sources: query count is
            // bounded by library pages, memory by one page, and every alias direction is resolved
            // by normalizing each live row in Kotlin instead of a LIKE scan per queued gallery.
            val sourceList = hitomiSources.toList()
            var afterId = 0L
            while (true) {
                val page = database.mangaQueries.getMangaTombstoneCandidatePage(
                    sourceIds = sourceList,
                    afterId = afterId,
                    limit = MAX_TOMBSTONE_BOUND_IDS.toLong(),
                    mapper = { id, sourceId, remoteUrl, lastModifiedAt ->
                        LiveMangaTombstoneRow(id, sourceId, remoteUrl, lastModifiedAt)
                    },
                ).awaitAsList()
                page.forEach(::collect)
                if (page.size < MAX_TOMBSTONE_BOUND_IDS) break
                afterId = page.last().id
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
