package tachiyomi.data.source

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.db.SqlDriver
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import exh.metadata.metadata.HitomiSearchMetadata
import komikun.hitomi.HitomiIdentity
import komikun.hitomi.HitomiUrl
import tachiyomi.data.Database
import tachiyomi.domain.source.repository.SourceMigrationRepository

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class SourceMigrationRepositoryImpl(
    private val database: Database,
    // KUN -->
    private val driver: Lazy<SqlDriver>,
    // KUN <--
) : SourceMigrationRepository {

    override suspend fun migrateSource(newId: Long, oldId: Long) {
        database.ehQueries.migrateSource(newId, oldId)
        // KUN -->
        // Merge entries follow their child manga, which `migrateSource` already moved.
        // Migrate saved searches & feeds
        database.ehQueries.migrateSourceSavedSearch(newId, oldId)
        database.ehQueries.migrateSourceFeed(newId, oldId)
        // KUN <--
    }

    // KUN -->
    override suspend fun migrateHitomiSource(
        newId: Long,
        oldId: Long,
        rewritePendingHistory: Boolean,
    ) {
        if (newId == oldId) return
        val oldRows = loadMangaIdentities(oldId)
        val newRows = loadMangaIdentities(newId)
        val pendingHistoryRows = if (rewritePendingHistory) {
            loadPendingHistoryDeletions(listOf(oldId, newId))
        } else {
            emptyList()
        }

        // Both sources can carry any legacy URL form of the same gallery. Group every row by the
        // canonical gallery URL it will end on and pick the favourite, else the older, row as the
        // survivor.
        val (merges, moves) = planMangaMerges(
            rows = oldRows + newRows,
            targetSourceId = newId,
            canonicalUrl = { HitomiSearchMetadata.canonicalUrl(it) },
        )
        // Queued SyncYomi v2 history tombstones are normally left opaque: an old migration must not
        // rewrite identities it cannot prove are safe. Only an explicit opt-in folds them onto the
        // target identity, with colliding keys keeping the latest removal time; a row already under
        // the target source with the canonical URL keeps its id.
        val pendingHistoryGroups = if (rewritePendingHistory) {
            planPendingHistoryGroups(
                rows = pendingHistoryRows,
                targetSourceId = { newId },
                canonicalUrl = { HitomiSearchMetadata.canonicalUrl(it) },
            )
        } else {
            emptyList()
        }

        database.transaction {
            val queries = database.hitomiMigrationQueries
            // The merge must not look like user edits, or every migrated entry is re-uploaded:
            // the chapter and manga triggers would stamp last_modified_at and bump version for
            // the rows whose histories, chapters, categories and tracks are folded together.
            // They are dropped for the transaction and recreated afterwards, like 49.sqm and
            // 75.sqm do; a rollback restores them with the rest of the transaction.
            executeDdl(DROP_SYNC_TRIGGERS)

            applyMangaChanges(merges, moves)
            applyPendingHistoryGroups(pendingHistoryGroups)

            // A saved search is also unique on (source, name): move the feeds off a colliding old
            // search before dropping it, then move the remaining searches and every feed source.
            queries.repointCollidedSavedSearchFeeds(newId = newId, oldId = oldId)
            queries.deleteCollidedOldSavedSearches(newId = newId, oldId = oldId)
            queries.moveOldSavedSearches(newId = newId, oldId = oldId)
            queries.moveOldFeedSources(newId = newId, oldId = oldId)
            queries.mergeSourceCategoryAssignments(newId = newId, oldId = oldId)
            queries.deleteSourceCategoryAssignments(oldId = oldId)

            executeDdl(CREATE_SYNC_TRIGGERS)
        }
    }

    override suspend fun canonicalizeHitomiUrls() {
        val merges = mutableListOf<Pair<Long, Long>>()
        val moves = mutableListOf<MangaMove>()
        HitomiIdentity.CANONICAL_SOURCE_IDS.forEach { sourceId ->
            val (sourceMerges, sourceMoves) = planMangaMerges(
                rows = loadMangaIdentities(sourceId),
                targetSourceId = sourceId,
                canonicalUrl = { HitomiUrl.canonicalUrlOrNull(it) },
            )
            merges += sourceMerges
            moves += sourceMoves
        }

        database.transaction {
            executeDdl(DROP_SYNC_TRIGGERS)
            applyMangaChanges(merges, moves)
            executeDdl(CREATE_SYNC_TRIGGERS)
        }
    }

    private suspend fun loadMangaIdentities(sourceId: Long): List<MangaIdentityRow> {
        return database.hitomiMigrationQueries
            .getMangaIdentitiesBySource(sourceId)
            .awaitAsList()
            .map {
                MangaIdentityRow(
                    id = it.id,
                    sourceId = it.source_id,
                    remoteUrl = it.remote_url,
                    isFavorite = it.is_favorite != 0L,
                )
            }
    }

    private suspend fun loadPendingHistoryDeletions(sourceIds: List<Long>): List<PendingHistoryDeletionRow> {
        return database.hitomiMigrationQueries
            .getPendingHistoryDeletionsBySources(sourceIds) { id, sourceId, mangaUrl, chapterUrl, removedAtMs ->
                PendingHistoryDeletionRow(
                    id = id,
                    sourceId = sourceId,
                    mangaUrl = mangaUrl,
                    chapterUrl = chapterUrl,
                    removedAtMs = removedAtMs,
                )
            }
            .awaitAsList()
    }

    /**
     * Groups [rows] (all destined for [targetSourceId]) by canonical gallery URL and picks the
     * favourite, else the lowest-id, row as survivor. Unparseable URLs ([canonicalUrl] returns
     * null) are left untouched.
     */
    private fun planMangaMerges(
        rows: List<MangaIdentityRow>,
        targetSourceId: Long,
        canonicalUrl: (String) -> String?,
    ): Pair<List<Pair<Long, Long>>, List<MangaMove>> {
        val groups = mutableMapOf<String, MutableList<MangaIdentityRow>>()
        rows.forEach { row ->
            val canonical = canonicalUrl(row.remoteUrl) ?: return@forEach
            groups.getOrPut(canonical) { mutableListOf() } += row
        }
        val merges = mutableListOf<Pair<Long, Long>>()
        val moves = mutableListOf<MangaMove>()
        groups.forEach { (canonical, groupRows) ->
            val sorted = groupRows
                .sortedBy { it.id }
                .sortedBy { if (it.isFavorite) 0 else 1 }
            val keep = sorted.first()
            sorted.drop(1).forEach { drop -> merges += keep.id to drop.id }
            if (keep.sourceId != targetSourceId || keep.remoteUrl != canonical) {
                moves += MangaMove(
                    mangaId = keep.id,
                    sourceId = targetSourceId,
                    remoteUrl = canonical,
                )
            }
        }
        return merges to moves
    }

    private fun planPendingHistoryGroups(
        rows: List<PendingHistoryDeletionRow>,
        targetSourceId: (PendingHistoryDeletionRow) -> Long,
        canonicalUrl: (String) -> String?,
    ): List<PendingHistoryGroup> {
        val groups = mutableMapOf<Triple<Long, String, String>, MutableList<PendingHistoryDeletionRow>>()
        rows.forEach { row ->
            val canonical = canonicalUrl(row.mangaUrl) ?: return@forEach
            val target = targetSourceId(row)
            groups.getOrPut(Triple(target, canonical, row.chapterUrl)) { mutableListOf() } += row
        }
        return groups.map { (target, groupRows) ->
            PendingHistoryGroup(
                sourceId = target.first,
                mangaUrl = target.second,
                chapterUrl = target.third,
                rows = groupRows,
            )
        }
    }

    private suspend fun applyMangaChanges(
        merges: List<Pair<Long, Long>>,
        moves: List<MangaMove>,
    ) {
        val queries = database.hitomiMigrationQueries
        merges.forEach { (keepId, dropId) -> mergeManga(keepId, dropId) }
        moves.forEach { move ->
            queries.moveMangaToSourceAndUrl(
                newSourceId = move.sourceId,
                remoteUrl = move.remoteUrl,
                mangaId = move.mangaId,
            )
        }
    }

    private suspend fun applyPendingHistoryGroups(groups: List<PendingHistoryGroup>) {
        val queries = database.hitomiMigrationQueries
        groups.forEach { group ->
            val rows = group.rows
            val keep = rows
                .firstOrNull { it.sourceId == group.sourceId && it.mangaUrl == group.mangaUrl }
                ?: rows.minBy { it.id }
            val removedAtMs = rows.maxOf { it.removedAtMs }
            if (
                keep.sourceId != group.sourceId ||
                keep.mangaUrl != group.mangaUrl ||
                keep.removedAtMs != removedAtMs
            ) {
                queries.updatePendingHistoryDeletion(
                    sourceId = group.sourceId,
                    mangaUrl = group.mangaUrl,
                    removedAtMs = removedAtMs,
                    id = keep.id,
                )
            }
            val dropIds = rows.filter { it.id != keep.id }.map { it.id }
            if (dropIds.isNotEmpty()) {
                queries.deletePendingHistoryDeletionsByIds(dropIds)
            }
        }
    }

    private suspend fun executeDdl(statements: List<String>) {
        statements.forEach { sql -> driver.value.execute(null, sql, 0).await() }
    }

    private suspend fun mergeManga(keepId: Long, dropId: Long) {
        val queries = database.hitomiMigrationQueries

        queries.mergeMergedChapterFields(keepId = keepId, dropId = dropId)
        queries.moveDropHistoryWithoutKeepHistory(keepId = keepId, dropId = dropId)
        queries.mergeKeepHistory(keepId = keepId, dropId = dropId)
        queries.deleteDropCollidingHistory(keepId = keepId, dropId = dropId)
        queries.deleteDropCollidingChapters(keepId = keepId, dropId = dropId)
        queries.repointDropChapters(keepId = keepId, dropId = dropId)
        queries.repointDropHistoryManga(keepId = keepId, dropId = dropId)

        queries.mergeExcludedScanlators(keepId = keepId, dropId = dropId)
        queries.deleteDropExcludedScanlators(dropId = dropId)
        // KNS -->
        queries.mergeIncludedLanguages(keepId = keepId, dropId = dropId)
        queries.deleteDropIncludedLanguages(dropId = dropId)
        // KNS <--

        queries.mergeMangaCategories(keepId = keepId, dropId = dropId)
        queries.deleteDropMangaCategories(dropId = dropId)

        queries.mergeMangaTracks(keepId = keepId, dropId = dropId)
        queries.deleteDropMangaTracks(dropId = dropId)

        queries.mergeLibraryUpdateErrors(keepId = keepId, dropId = dropId)
        queries.deleteDropLibraryUpdateErrors(dropId = dropId)

        queries.moveDropLibraryRemoval(keepId = keepId, dropId = dropId)
        queries.deleteDropLibraryRemoval(dropId = dropId)

        queries.repointMergeInfo(keepId = keepId, dropId = dropId)
        queries.copyDropMergeSettings(keepId = keepId, dropId = dropId)
        queries.mergeKeepMergeInfo(keepId = keepId, dropId = dropId)
        queries.copyDropMergeEntries(keepId = keepId, dropId = dropId)
        queries.repointMergedEntriesChild(keepId = keepId, dropId = dropId)
        queries.deleteDropMergedEntriesChild(dropId = dropId)
        queries.deleteDropMergeEntries(dropId = dropId)
        queries.deleteDropMerge(dropId = dropId)

        queries.mergeMangaUserFields(keepId = keepId, dropId = dropId)
        queries.deleteMergedManga(dropId = dropId)
    }

    private data class MangaIdentityRow(
        val id: Long,
        val sourceId: Long,
        val remoteUrl: String,
        val isFavorite: Boolean,
    )

    private data class MangaMove(
        val mangaId: Long,
        val sourceId: Long,
        val remoteUrl: String,
    )

    private data class PendingHistoryDeletionRow(
        val id: Long,
        val sourceId: Long,
        val mangaUrl: String,
        val chapterUrl: String,
        val removedAtMs: Long,
    )

    private data class PendingHistoryGroup(
        val sourceId: Long,
        val mangaUrl: String,
        val chapterUrl: String,
        val rows: List<PendingHistoryDeletionRow>,
    )

    private companion object {
        // The sync/version triggers dropped around the merge; SQLDelight cannot express their
        // creation as a query (it already owns them as schema objects), so the current
        // definitions from manga.sq, chapter.sq, manga_category.sq, manga_track.sq and
        // source_category.sq are repeated here, exactly as 75.sqm does for the schema migration.
        val DROP_SYNC_TRIGGERS = listOf(
            "DROP TRIGGER IF EXISTS update_last_modified_at_mangas",
            "DROP TRIGGER IF EXISTS update_last_favorited_at_mangas",
            "DROP TRIGGER IF EXISTS update_manga_version",
            "DROP TRIGGER IF EXISTS update_last_modified_at_chapters",
            "DROP TRIGGER IF EXISTS update_chapter_and_manga_version",
            "DROP TRIGGER IF EXISTS insert_manga_category_update_version",
            "DROP TRIGGER IF EXISTS delete_manga_category_update_version",
            "DROP TRIGGER IF EXISTS insert_manga_track_update_version",
            "DROP TRIGGER IF EXISTS update_manga_track_update_version",
            "DROP TRIGGER IF EXISTS delete_manga_track_update_version",
            "DROP TRIGGER IF EXISTS insert_source_category_assignment_update_version",
            "DROP TRIGGER IF EXISTS delete_source_category_assignment_update_version",
        )

        val CREATE_SYNC_TRIGGERS = listOf(
            """
            CREATE TRIGGER update_last_modified_at_mangas
            AFTER UPDATE ON manga
            FOR EACH ROW
            WHEN new.is_syncing = 0 AND old.is_syncing = 0 AND new.last_modified_at IS old.last_modified_at
            BEGIN
              UPDATE manga
              SET last_modified_at = strftime('%s', 'now')
              WHERE id = new.id;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER update_last_favorited_at_mangas
            AFTER UPDATE OF user_favorite_at ON manga
            WHEN new.is_syncing = 0 AND (
                new.user_favorite_at IS NOT old.user_favorite_at
                OR (new.user_favorite_at IS NOT NULL AND old.favorite_modified_at IS NULL)
            )
            BEGIN
              UPDATE manga
              SET favorite_modified_at = strftime('%s', 'now')
              WHERE id = new.id;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER update_manga_version AFTER UPDATE ON manga
            BEGIN
                UPDATE manga SET version = version + 1
                WHERE id = new.id AND new.is_syncing = 0 AND (
                    new.remote_url IS NOT old.remote_url OR
                    new.remote_description IS NOT old.remote_description OR
                    new.user_favorite_at IS NOT old.user_favorite_at OR
                    new.user_reader_flags != old.user_reader_flags OR
                    new.user_chapter_flags != old.user_chapter_flags OR
                    new.user_notes != old.user_notes
                );
            END
            """.trimIndent(),
            """
            CREATE TRIGGER update_last_modified_at_chapters
            AFTER UPDATE ON chapter
            FOR EACH ROW
            WHEN new.is_syncing = 0 AND old.is_syncing = 0 AND new.last_modified_at IS old.last_modified_at
            BEGIN
              UPDATE chapter
              SET last_modified_at = strftime('%s', 'now')
              WHERE id = new.id;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER update_chapter_and_manga_version AFTER UPDATE ON chapter
            WHEN new.is_syncing = 0 AND (
                new.user_read != old.user_read OR
                new.user_bookmark != old.user_bookmark OR
                new.user_last_page_read != old.user_last_page_read
            )
            BEGIN
                UPDATE chapter SET version = version + 1
                WHERE id = new.id;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER insert_manga_category_update_version AFTER INSERT ON manga_category
            BEGIN
                UPDATE manga
                SET version = version + 1
                WHERE id = new.manga_id AND (SELECT is_syncing FROM manga WHERE id = new.manga_id) = 0;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER delete_manga_category_update_version AFTER DELETE ON manga_category
            BEGIN
                UPDATE manga
                SET version = version + 1
                WHERE id = old.manga_id AND (SELECT is_syncing FROM manga WHERE id = old.manga_id) = 0;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER insert_manga_track_update_version AFTER INSERT ON manga_track
            BEGIN
                UPDATE manga
                SET version = version + 1
                WHERE id = new.manga_id AND (SELECT is_syncing FROM manga WHERE id = new.manga_id) = 0;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER update_manga_track_update_version AFTER UPDATE ON manga_track
            BEGIN
                UPDATE manga
                SET version = version + 1
                WHERE id = new.manga_id AND (SELECT is_syncing FROM manga WHERE id = new.manga_id) = 0;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER delete_manga_track_update_version AFTER DELETE ON manga_track
            BEGIN
                UPDATE manga
                SET version = version + 1
                WHERE id = old.manga_id AND (SELECT is_syncing FROM manga WHERE id = old.manga_id) = 0;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER insert_source_category_assignment_update_version AFTER INSERT ON source_category_assignment
            BEGIN
                UPDATE source_category
                SET state_version = state_version + 1
                WHERE id = new.category_id AND (SELECT state_is_syncing FROM source_category WHERE id = new.category_id) = 0;
            END
            """.trimIndent(),
            """
            CREATE TRIGGER delete_source_category_assignment_update_version AFTER DELETE ON source_category_assignment
            BEGIN
                UPDATE source_category
                SET state_version = state_version + 1
                WHERE id = old.category_id AND (SELECT state_is_syncing FROM source_category WHERE id = old.category_id) = 0;
            END
            """.trimIndent(),
        )
    }
    // KUN <--
}
