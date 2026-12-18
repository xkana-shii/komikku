package tachiyomi.data.source

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.db.SqlDriver
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import exh.metadata.metadata.HitomiSearchMetadata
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
    override suspend fun migrateHitomiSource(newId: Long, oldId: Long) {
        if (newId == oldId) return
        val oldRows = database.hitomiMigrationQueries
            .getMangaIdentitiesBySource(oldId)
            .awaitAsList()
        val newRows = database.hitomiMigrationQueries
            .getMangaIdentitiesBySource(newId)
            .awaitAsList()
        val pendingHistoryRows = database.hitomiMigrationQueries
            .getPendingHistoryDeletionsBySources(listOf(oldId, newId)) { id, sourceId, mangaUrl, chapterUrl, removedAtMs ->
                PendingHistoryDeletionRow(
                    id = id,
                    sourceId = sourceId,
                    mangaUrl = mangaUrl,
                    chapterUrl = chapterUrl,
                    removedAtMs = removedAtMs,
                )
            }
            .awaitAsList()

        // Both sources can carry any legacy URL form of the same gallery. Group every row by the
        // canonical gallery URL it will end on and pick the favourite, else the older, row as the
        // survivor.
        val groups = (oldRows + newRows).groupBy { HitomiSearchMetadata.canonicalUrl(it.remote_url) }
        val merges = mutableListOf<Pair<Long, Long>>()
        val moves = mutableListOf<Triple<Long, Long, String>>()
        groups.forEach { (canonicalUrl, rows) ->
            val sorted = rows
                .sortedBy { it.id }
                .sortedBy { if (it.is_favorite != 0L) 0 else 1 }
            val keep = sorted.first()
            sorted.drop(1).forEach { drop -> merges += keep.id to drop.id }
            if (keep.source_id != newId || keep.remote_url != canonicalUrl) {
                moves += Triple(keep.id, newId, canonicalUrl)
            }
        }
        // Queued SyncYomi v2 history tombstones are keyed on (source_id, manga_url, chapter_url), so
        // they follow the same canonicalisation and source move; colliding keys collapse to one row
        // with the latest removal time. A row already under the target source with the canonical
        // URL keeps its id.
        val pendingHistoryGroups = pendingHistoryRows.groupBy { row ->
            Triple(newId, HitomiSearchMetadata.canonicalUrl(row.mangaUrl), row.chapterUrl)
        }

        database.transaction {
            val queries = database.hitomiMigrationQueries
            // The merge must not look like user edits, or every migrated entry is re-uploaded:
            // the chapter and manga triggers would stamp last_modified_at and bump version for
            // the rows whose histories, chapters, categories and tracks are folded together.
            // They are dropped for the transaction and recreated afterwards, like 49.sqm and
            // 75.sqm do; a rollback restores them with the rest of the transaction.
            executeDdl(DROP_SYNC_TRIGGERS)

            merges.forEach { (keepId, dropId) -> mergeManga(keepId, dropId) }
            moves.forEach { (mangaId, sourceId, url) ->
                queries.moveMangaToSourceAndUrl(
                    newSourceId = sourceId,
                    remoteUrl = url,
                    mangaId = mangaId,
                )
            }

            pendingHistoryGroups.forEach { (target, rows) ->
                val (targetSourceId, canonicalUrl, _) = target
                val keep = rows
                    .firstOrNull { it.sourceId == targetSourceId && it.mangaUrl == canonicalUrl }
                    ?: rows.minBy { it.id }
                val removedAtMs = rows.maxOf { it.removedAtMs }
                if (
                    keep.sourceId != targetSourceId ||
                    keep.mangaUrl != canonicalUrl ||
                    keep.removedAtMs != removedAtMs
                ) {
                    queries.updatePendingHistoryDeletion(
                        sourceId = targetSourceId,
                        mangaUrl = canonicalUrl,
                        removedAtMs = removedAtMs,
                        id = keep.id,
                    )
                }
                val dropIds = rows.filter { it.id != keep.id }.map { it.id }
                if (dropIds.isNotEmpty()) {
                    queries.deletePendingHistoryDeletionsByIds(dropIds)
                }
            }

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

    private data class PendingHistoryDeletionRow(
        val id: Long,
        val sourceId: Long,
        val mangaUrl: String,
        val chapterUrl: String,
        val removedAtMs: Long,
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
