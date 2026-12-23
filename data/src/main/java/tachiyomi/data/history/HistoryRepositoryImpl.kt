package tachiyomi.data.history

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.flow.Flow
import logcat.LogPriority
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.repository.HistoryChapterEntry
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.history.repository.PendingHistoryDeletion
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Clock

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class HistoryRepositoryImpl(
    private val database: Database,
) : HistoryRepository {

    override fun getHistory(
        query: String,
        // KMK -->
        unfinishedManga: Boolean?,
        unfinishedChapter: Boolean?,
        nonLibraryEntries: Boolean?,
        // KMK <--
        // KUN -->
        includedCategories: List<Long>,
        excludedCategories: List<Long>,
        inclusionWins: Boolean,
        // KUN <--
    ): Flow<List<HistoryWithRelations>> {
        return database.historyViewQueries
            .history(
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                unfinishedManga?.toLong(),
                unfinishedChapter,
                nonLibraryEntries,
                // KMK <--
                // KUN -->
                includedEmpty = includedCategories.isEmpty(),
                includedCategories = includedCategories,
                excludedEmpty = excludedCategories.isEmpty(),
                excludedCategories = excludedCategories,
                inclusionWins = inclusionWins,
                // KUN <--
                query,
                HistoryMapper::mapHistoryWithRelations,
            )
            .subscribeToList()
    }

    override suspend fun getTotalReadDuration(): Long {
        return database.historyQueries
            .getReadDuration()
            .awaitAsOne()
    }

    override suspend fun getHistoryByMangaId(mangaId: Long): List<History> {
        return database.historyQueries
            .getHistoryByMangaId(mangaId, HistoryMapper::mapHistory)
            .awaitAsList()
    }

    override suspend fun getHistoryByMangaIds(mangaIds: List<Long>): Map<Long, List<History>> {
        return database.historyQueries
            .getHistoryByMangaIds(mangaIds) { mangaId, id, chapterId, readAt, readDuration ->
                mangaId to HistoryMapper.mapHistory(id, chapterId, readAt, readDuration)
            }
            .awaitAsList()
            .groupBy({ it.first }, { it.second })
    }

    // KUN -->
    override suspend fun getHistoryChapterEntriesByMangaIds(mangaIds: List<Long>): List<HistoryChapterEntry> {
        // one bind variable per id, so a whole library needs chunking to fit SQLite's limit
        return mangaIds.chunked(MAX_BOUND_IDS).flatMap { chunk ->
            database.historyQueries
                .getHistoryChapterEntriesByMangaIds(chunk) { mangaId, historyId, chapterUrl, readAt ->
                    HistoryChapterEntry(
                        historyId = historyId,
                        mangaId = mangaId,
                        chapterUrl = chapterUrl,
                        readAt = readAt,
                    )
                }
                .awaitAsList()
        }
    }

    override suspend fun removeHistory(historyIds: List<Long>, queueForSync: Boolean) {
        try {
            // KUN -->
            // Read once, outside the chunk loop, so the chunks of one removal cannot straddle it.
            val removedAtMs = if (queueForSync) Clock.System.now().toEpochMilliseconds() else 0L
            // KUN <--
            // one bind variable per id, so a select-all needs chunking to fit SQLite's variable limit;
            // the transaction keeps the chunks all-or-nothing.
            database.transaction {
                // KUN -->
                // The tombstone is queued before the rows are reset: its identities come from the
                // joined chapter and manga, which the row still reaches. Same transaction, so a
                // removal is either queued and reset, or neither. The raw identities go in one
                // statement per chunk; only the canonical Hitomi aliases need the target rows.
                if (queueForSync) {
                    historyIds.chunked(MAX_BOUND_IDS).forEach { chunk ->
                        database.historyQueries.queuePendingHistoryDeletionsByIds(removedAtMs, chunk)
                        val targets = database.historyQueries
                            .getHistoryDeletionTargetsByIds(chunk) { sourceId, mangaUrl, chapterUrl ->
                                HistoryIdentity(sourceId, mangaUrl, chapterUrl)
                            }
                            .awaitAsList()
                        queueCanonicalHistoryDeletionAliases(targets, removedAtMs)
                    }
                }
                // KUN <--
                historyIds.chunked(MAX_BOUND_IDS).forEach {
                    database.historyQueries.removeHistoryByIds(it)
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    override suspend fun removeHistoryByMangaIds(mangaIds: List<Long>, queueForSync: Boolean) {
        try {
            // KUN -->
            val removedAtMs = if (queueForSync) Clock.System.now().toEpochMilliseconds() else 0L
            // KUN <--
            database.transaction {
                // KUN -->
                if (queueForSync) {
                    mangaIds.chunked(MAX_BOUND_IDS).forEach { chunk ->
                        database.historyQueries.queuePendingHistoryDeletionsByMangaIds(removedAtMs, chunk)
                        val targets = database.historyQueries
                            .getHistoryDeletionTargetsByMangaIds(chunk) { sourceId, mangaUrl, chapterUrl ->
                                HistoryIdentity(sourceId, mangaUrl, chapterUrl)
                            }
                            .awaitAsList()
                        queueCanonicalHistoryDeletionAliases(targets, removedAtMs)
                    }
                }
                // KUN <--
                mangaIds.chunked(MAX_BOUND_IDS).forEach {
                    database.historyQueries.removeHistoryByMangaIds(it)
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    override suspend fun removeAllHistory(queueForSync: Boolean): Boolean {
        return try {
            // KUN -->
            // A soft delete: every row that still has a read date is reset and, when the configured
            // sync can deliver a tombstone, queued — the same removal as the other two paths, over
            // the whole table.
            //
            // One full-table UPDATE, and its only caller is a `viewModelScope` (Main) handler, so the
            // hop belongs here; the other two paths are reached from `appScope` (IO).
            // KUN <--
            withIOContext {
                database.transaction {
                    // KUN -->
                    if (queueForSync) {
                        val removedAtMs = Clock.System.now().toEpochMilliseconds()
                        // All raw identities in one statement, then the canonical Hitomi aliases
                        // page by page so a whole-library removal never materialises its targets.
                        database.historyQueries.queueAllPendingHistoryDeletions(removedAtMs)
                        val hitomiSourceIds = HitomiIdentity.CANONICAL_SOURCE_IDS
                        var afterId = 0L
                        while (true) {
                            val page = database.historyQueries
                                .getHistoryDeletionTargetsPageAfterId(
                                    afterId = afterId,
                                    sourceIds = hitomiSourceIds,
                                    limit = MAX_HISTORY_ALIAS_PAGE_SIZE.toLong(),
                                ) { historyId, sourceId, mangaUrl, chapterUrl ->
                                    historyId to HistoryIdentity(sourceId, mangaUrl, chapterUrl)
                                }
                                .awaitAsList()
                            queueCanonicalHistoryDeletionAliases(page.map { it.second }, removedAtMs)
                            if (page.size < MAX_HISTORY_ALIAS_PAGE_SIZE) break
                            afterId = page.last().first
                        }
                    }
                    // KUN <--
                    database.historyQueries.removeAllHistory()
                }
            }
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
            false
        }
    }

    override suspend fun getPendingHistoryDeletions(
        limit: Int,
        afterId: Long,
    ): List<PendingHistoryDeletion> {
        return database.historyQueries
            .getPendingHistoryDeletions(afterId, limit.toLong()) { id, sourceId, mangaUrl, chapterUrl, removedAtMs ->
                PendingHistoryDeletion(
                    id = id,
                    sourceId = sourceId,
                    mangaUrl = mangaUrl,
                    chapterUrl = chapterUrl,
                    removedAtMs = removedAtMs,
                )
            }
            .awaitAsList()
    }

    override suspend fun clearPendingHistoryDeletion(ids: List<Long>) {
        try {
            database.transaction {
                ids.chunked(MAX_BOUND_IDS).forEach { database.historyQueries.clearPendingHistoryDeletion(it) }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    override suspend fun clearAllPendingHistoryDeletions() {
        // KUN -->
        // Dispatched here rather than at the call sites: one of them is a Compose settings callback
        // on Main, and this is a full-table update whenever anything is queued.
        // KUN <--
        withIOContext {
            database.historyQueries.clearAllPendingHistoryDeletions()
        }
    }
    // KUN <--

    // KMK -->
    override suspend fun resetHistory(historyIds: List<Long>) {
        try {
            // KUN -->
            // One bind variable per id, so a select-all needs chunking to fit SQLite's variable limit;
            // the transaction keeps the chunks all-or-nothing.
            database.transaction {
                historyIds.chunked(MAX_BOUND_IDS).forEach { database.historyQueries.resetHistoryByIds(it) }
            }
            // KUN <--
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
            // KNS --> Sync must not advance its cursor when a history reset failed.
            throw e
            // KNS <--
        }
    }

    override suspend fun resetHistoryByMangaIds(mangaIds: List<Long>) {
        try {
            // KUN -->
            database.transaction {
                mangaIds.chunked(MAX_BOUND_IDS).forEach { database.historyQueries.resetHistoryByMangaIds(it) }
            }
            // KUN <--
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }
    // KMK <--

    override suspend fun deleteResetHistory() {
        database.historyQueries.removeResettedHistory()
    }

    override suspend fun upsertHistory(historyUpdate: HistoryUpdate) {
        try {
            // KUN -->
            // The read supersedes a removal the server has not been told about, so the queue entry
            // goes with the write: the tombstone must not be sent over the read that replaced it.
            database.transaction {
                upsertHistoryRows(listOf(historyUpdate))
            }
            // KUN <--
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    // SY -->
    override suspend fun upsertHistory(historyUpdates: List<HistoryUpdate>) {
        try {
            database.transaction {
                // KUN -->
                // Write every update in order, then cancel the queued removals once per batch: the
                // upsert never writes the queue, so cancelling after all writes is equivalent to
                // cancelling after each one.
                upsertHistoryRows(historyUpdates)
                // KUN <--
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }
    // SY <--

    // KUN -->
    /**
     * The `(source id, manga url, chapter url)` identity of a history tombstone row.
     */
    private data class HistoryIdentity(
        val sourceId: Long,
        val mangaUrl: String,
        val chapterUrl: String,
    )

    /**
     * The identities a removed local history row queues: its raw identity, plus the canonical
     * Hitomi alias when it is a legacy row, so both forms are covered with the same removal time.
     */
    private fun historyDeletionIdentities(identity: HistoryIdentity): List<HistoryIdentity> {
        val (canonicalSourceId, canonicalMangaUrl) =
            HitomiIdentity.normalizeIdentity(identity.sourceId, identity.mangaUrl)
        return if (canonicalSourceId == identity.sourceId && canonicalMangaUrl == identity.mangaUrl) {
            listOf(identity)
        } else {
            listOf(
                identity,
                HistoryIdentity(canonicalSourceId, canonicalMangaUrl, identity.chapterUrl),
            )
        }
    }

    /**
     * Queues the canonical Hitomi alias of each legacy target sharing [removedAtMs]; the raw
     * identity is already queued by the bulk insert of its removal path.
     */
    private suspend fun queueCanonicalHistoryDeletionAliases(
        targets: List<HistoryIdentity>,
        removedAtMs: Long,
    ) {
        targets.forEach { target ->
            historyDeletionIdentities(target).forEach { identity ->
                if (identity != target) {
                    database.historyQueries.queuePendingHistoryDeletion(
                        sourceId = identity.sourceId,
                        mangaUrl = identity.mangaUrl,
                        chapterUrl = identity.chapterUrl,
                        removedAtMs = removedAtMs,
                    )
                }
            }
        }
    }

    /** Writes [historyUpdates] in order, then cancels the tombstones their reads supersede. */
    private suspend fun upsertHistoryRows(historyUpdates: List<HistoryUpdate>) {
        historyUpdates.forEach { historyUpdate ->
            database.historyQueries.upsert(
                chapterId = historyUpdate.chapterId,
                readAt = historyUpdate.readAt,
                readDuration = historyUpdate.sessionReadDuration,
            )
        }
        if (historyUpdates.isNotEmpty()) {
            cancelPendingHistoryDeletions(historyUpdates.map { it.chapterId })
        }
    }

    /**
     * Drops the queued removals real reads supersede: each chapter's raw identity, its canonical
     * Hitomi alias, and any Hitomi queue row whose own canonicalized identity matches that chapter.
     * The last pass finds a legacy alias left queued after the manga row was canonicalised, which
     * the current identity alone cannot name. One identity lookup and one pending lookup cover a
     * whole bind chunk instead of querying per chapter.
     */
    private suspend fun cancelPendingHistoryDeletions(chapterIds: List<Long>) {
        val distinctChapterIds = chapterIds.distinct()
        val identitiesByChapterId = LinkedHashMap<Long, HistoryIdentity>()
        distinctChapterIds.chunked(MAX_BOUND_IDS).forEach { chunk ->
            database.historyQueries
                .getChapterHistoryIdentitiesByChapterIds(chunk) { chapterId, sourceId, mangaUrl, chapterUrl ->
                    chapterId to HistoryIdentity(sourceId, mangaUrl, chapterUrl)
                }
                .awaitAsList()
                .forEach { (chapterId, identity) -> identitiesByChapterId[chapterId] = identity }
        }
        if (identitiesByChapterId.isEmpty()) return

        val keysToDelete = LinkedHashSet<HistoryIdentity>()
        val currentHitomiIdentitiesByChapterUrl = HashMap<String, MutableSet<Pair<Long, String>>>()
        identitiesByChapterId.values.forEach { identity ->
            historyDeletionIdentities(identity).forEach { keysToDelete += it }
            if (HitomiIdentity.isHitomiSourceId(identity.sourceId)) {
                currentHitomiIdentitiesByChapterUrl
                    .getOrPut(identity.chapterUrl) { HashSet() } +=
                    HitomiIdentity.normalizeIdentity(identity.sourceId, identity.mangaUrl)
            }
        }

        currentHitomiIdentitiesByChapterUrl.keys.toList().chunked(MAX_BOUND_IDS).forEach { chunk ->
            database.historyQueries
                .getPendingHistoryDeletionsByChapterUrls(chunk) { sourceId, mangaUrl, chapterUrl ->
                    HistoryIdentity(sourceId, mangaUrl, chapterUrl)
                }
                .awaitAsList()
                .forEach { pending ->
                    val currentIdentities = currentHitomiIdentitiesByChapterUrl[pending.chapterUrl]
                        ?: return@forEach
                    if (
                        HitomiIdentity.normalizeIdentity(pending.sourceId, pending.mangaUrl) in
                        currentIdentities
                    ) {
                        keysToDelete += pending
                    }
                }
        }
        keysToDelete.forEach { alias ->
            database.historyQueries.deletePendingHistoryDeletionByKey(
                sourceId = alias.sourceId,
                mangaUrl = alias.mangaUrl,
                chapterUrl = alias.chapterUrl,
            )
        }
    }
    // KUN <--
}

// KUN -->
/** Bind ids per statement: SQLite allows 999 variables before Android 11, 32766 after. */
private const val MAX_BOUND_IDS = 900

/**
 * History rows per canonical-alias page on "clear all history": bounds memory by never
 * materialising every live history row at once. The page query's bind variables come from the
 * fixed Hitomi source-id list plus `afterId` and `limit`, independent of this page size.
 */
private const val MAX_HISTORY_ALIAS_PAGE_SIZE = 400
// KUN <--
