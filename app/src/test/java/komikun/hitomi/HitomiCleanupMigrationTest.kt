// KUN -->
package komikun.hitomi

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.domain.sync.SyncPreferences
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import mihon.core.migration.MigrationContext
import mihon.core.migration.migrations.HitomiCleanupMigration
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.source.SourceMigrationRepositoryImpl

/**
 * `75.sqm` canonicalised Hitomi rows once, but rows written after it (or restored from a legacy
 * backup) can still carry a legacy URL form or a duplicate. The cleanup migration canonicalises
 * every Hitomi source id separately, folds colliding rows, leaves unparseable URLs and non-Hitomi
 * rows untouched, and preserves sync versions/timestamps (and hence the trigger-driven sync
 * state). Pending tombstone queues and `pending_history_deletion` rows stay opaque: cleanup never
 * re-keys them in place.
 */
class HitomiCleanupMigrationTest {

    private val hitomiA = HitomiIdentity.SOURCE_IDS[1]
    private val hitomiB = HitomiIdentity.SOURCE_IDS[2]
    private val oldHitomi = HitomiIdentity.OLD_SOURCE_ID

    @Test
    fun `cleanup canonicalises hitomi rows per source merges collisions and keeps sync state`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                driver.execute(null, "PRAGMA foreign_keys = ON", 0).await()
                // The category/track insert triggers would bump the seed rows' version before the
                // migration runs; the migration drops and recreates every sync trigger itself.
                driver.execute(null, "DROP TRIGGER IF EXISTS insert_manga_category_update_version", 0).await()
                driver.execute(null, "DROP TRIGGER IF EXISTS insert_manga_track_update_version", 0).await()

                seedDatabase(driver)
                val categoryStateBefore = driver.sourceCategoryState()
                val savedSearchBefore = driver.scalarRow("SELECT _id, source, name FROM saved_search ORDER BY _id", 3)
                val assignmentBefore = driver.scalarRow(
                    "SELECT source_id, category_id FROM source_category_assignment ORDER BY source_id, category_id",
                    2,
                )
                val pendingHistoryBefore = driver.scalarRow(
                    "SELECT id, source_id, manga_url, chapter_url, removed_at_ms FROM pending_history_deletion ORDER BY id",
                    5,
                )

                val repository = SourceMigrationRepositoryImpl(
                    DatabaseBindings.providesDatabase(driver),
                    lazyOf(driver),
                )
                val migration = HitomiCleanupMigration(repository)

                migration.invoke(MigrationContext(dryrun = false, previousVersion = 90)) shouldBe true

                // Gallery 111 under source A: the canonical favourite survived the legacy duplicate
                // and absorbed its children, user fields, merge data and historical version.
                driver.scalarLong("SELECT count(*) FROM manga WHERE source_id = $hitomiA AND remote_url = '${canonical(111)}'") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 20") shouldBe 0L
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 10") shouldBe canonical(111)
                driver.scalarLong("SELECT user_favorite_at FROM manga WHERE id = 10") shouldBe 1000L
                driver.scalarLong("SELECT favorite_modified_at FROM manga WHERE id = 10") shouldBe 500L
                driver.scalarString("SELECT user_notes FROM manga WHERE id = 10") shouldBe "keep note"
                driver.scalarLong("SELECT user_reader_flags FROM manga WHERE id = 10") shouldBe 4L
                driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 10") shouldBe 8L
                driver.scalarLong("SELECT state_cover_last_modified FROM manga WHERE id = 10") shouldBe 200L
                driver.scalarString("SELECT user_title FROM manga WHERE id = 10") shouldBe "Edited"
                driver.scalarString("SELECT remote_description FROM manga WHERE id = 10") shouldBe "Duplicate description"
                driver.scalarString("SELECT remote_cover FROM manga WHERE id = 10") shouldBe "https://keeper/cover"
                driver.scalarLong("SELECT version FROM manga WHERE id = 10") shouldBe 5L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 10") shouldBe 200L

                driver.scalarLong("SELECT count(*) FROM chapter WHERE manga_id = 10") shouldBe 2L
                driver.scalarLong("SELECT count(*) FROM chapter WHERE id = 101") shouldBe 0L
                driver.scalarLong("SELECT count(*) FROM chapter WHERE id = 102 AND manga_id = 10") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM history") shouldBe 2L
                driver.scalarLong("SELECT chapter_id FROM history WHERE id = 200") shouldBe 100L
                driver.scalarLong("SELECT read_at FROM history WHERE id = 200") shouldBe 2000L
                driver.scalarLong("SELECT read_duration FROM history WHERE id = 200") shouldBe 30L
                driver.scalarLong("SELECT manga_id FROM history WHERE id = 202") shouldBe 10L
                driver.scalarLong("SELECT count(*) FROM excluded_scanlator WHERE manga_id = 10") shouldBe 2L
                driver.scalarLong("SELECT count(*) FROM manga_category WHERE manga_id = 10") shouldBe 2L
                driver.scalarLong("SELECT count(*) FROM manga_track WHERE manga_id = 10") shouldBe 2L
                driver.scalarLong("SELECT remote_id FROM manga_track WHERE manga_id = 10 AND tracker_id = 1") shouldBe 10L
                driver.scalarLong("SELECT count(*) FROM libraryUpdateError WHERE manga_id = 10") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM library_removal WHERE manga_id = 10") shouldBe 0L
                driver.scalarLong("SELECT count(*) FROM merge WHERE manga_id = 10") shouldBe 1L
                driver.scalarLong("SELECT chapter_sort_mode FROM merge WHERE manga_id = 10") shouldBe 1L
                driver.scalarLong("SELECT info_manga_id FROM merge WHERE manga_id = 10") shouldBe 50L
                driver.scalarLong("SELECT copy_read_state FROM merge WHERE manga_id = 10") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM merge WHERE manga_id = 20") shouldBe 0L
                driver.scalarLong("SELECT manga_id FROM merged_entry WHERE merge_id = 10") shouldBe 50L
                driver.scalarLong("SELECT chapter_priority FROM merged_entry WHERE merge_id = 10") shouldBe 5L

                // Single legacy row and two non-favourite legacy forms are moved / merged, keeping
                // the old row and its sync version/timestamps.
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 21") shouldBe canonical(112)
                driver.scalarLong("SELECT version FROM manga WHERE id = 21") shouldBe 4L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 21") shouldBe 400L
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 24") shouldBe 0L
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 23") shouldBe canonical(114)
                driver.scalarLong("SELECT version FROM manga WHERE id = 23") shouldBe 6L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 23") shouldBe 600L
                driver.scalarLong("SELECT count(*) FROM library_removal WHERE manga_id = 23") shouldBe 1L

                // Unparseable Hitomi URL and non-Hitomi rows are untouched.
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 22") shouldBe "/manga/not-a-number.html"
                driver.scalarLong("SELECT version FROM manga WHERE id = 22") shouldBe 3L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 22") shouldBe 300L
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 50") shouldBe "/other/50"
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 51") shouldBe "/doujinshi/some-slug-111.html"

                // The same gallery id under another Hitomi source id is a separate row: source B
                // collapses its own legacy duplicate but is never merged into source A.
                driver.scalarLong("SELECT count(*) FROM manga WHERE remote_url = '${canonical(111)}'") shouldBe 2L
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 30") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 31") shouldBe 0L
                driver.scalarLong("SELECT source_id FROM manga WHERE id = 30") shouldBe hitomiB
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 30") shouldBe canonical(111)
                driver.scalarLong("SELECT version FROM manga WHERE id = 30") shouldBe 4L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 30") shouldBe 200L
                driver.scalarLong("SELECT source_id FROM manga WHERE id = 10") shouldBe hitomiA

                // The old in-app id is still Hitomi for canonicalisation, but stays its own source.
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 40") shouldBe canonical(115)
                driver.scalarLong("SELECT source_id FROM manga WHERE id = 40") shouldBe oldHitomi

                // Pending history tombstones stay opaque: cleanup does not re-key, collapse or
                // otherwise rewrite a queued deletion row.
                driver.scalarLong("SELECT count(*) FROM pending_history_deletion") shouldBe 7L
                driver.scalarRow(
                    "SELECT id, source_id, manga_url, chapter_url, removed_at_ms FROM pending_history_deletion ORDER BY id",
                    5,
                ) shouldBe pendingHistoryBefore
                driver.scalarLong(
                    "SELECT count(*) FROM pending_history_deletion WHERE source_id = $hitomiA " +
                        "AND manga_url = '/doujinshi/some-slug-111.html' AND chapter_url = '/c/1' AND removed_at_ms = 300",
                ) shouldBe 1L

                // Saved searches, feeds, source-category assignments and category sync state are
                // not moved or merged by the URL cleanup.
                driver.sourceCategoryState() shouldBe categoryStateBefore
                driver.scalarRow("SELECT _id, source, name FROM saved_search ORDER BY _id", 3) shouldBe savedSearchBefore
                driver.scalarRow(
                    "SELECT source_id, category_id FROM source_category_assignment ORDER BY source_id, category_id",
                    2,
                ) shouldBe assignmentBefore

                // The dropped sync triggers are back, and post-migration edits still stamp/bump.
                triggerCount(driver) shouldBe 12L
                driver.execute(null, "UPDATE manga SET remote_description = 'edited later' WHERE id = 10", 0).await()
                ((driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 10") ?: 0) > 200L) shouldBe true
                driver.scalarLong("SELECT version FROM manga WHERE id = 10") shouldBe 6L

                // A second run changes no row, version, timestamp or pending tombstone.
                val snapshotAfterFirst = driver.cleanupSnapshot()
                val stateBeforeSecond = categoryStateBefore
                migration.invoke(MigrationContext(dryrun = false, previousVersion = 90)) shouldBe true
                driver.cleanupSnapshot() shouldBe snapshotAfterFirst
                driver.sourceCategoryState() shouldBe stateBeforeSecond
                triggerCount(driver) shouldBe 12L
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `pending tombstone preference queues stay opaque and untouched`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val store = InMemoryPreferenceStore()
                val syncPreferences = SyncPreferences(store)
                val mangaKeys = setOf(
                    "$oldHitomi|/manga/old-111.html",
                    "@12345|$hitomiA|/doujinshi/some-slug-111.html",
                    "@999|$hitomiA|${canonical(111)}",
                    "@500|$hitomiA|${canonical(222)}",
                    "100|/doujinshi/some-slug-111.html",
                    "not-a-key",
                )
                val chapterKeys = setOf(
                    "$oldHitomi|/manga/old-333.html\u001f/chapter/1",
                    "$hitomiA|/imageset/slug-334.html\u001f/chapter/2",
                    "$hitomiA|${canonical(335)}\u001f/chapter/3",
                    "$hitomiA|/manga/slug-335.html\u001f/chapter/3",
                    "100|/doujinshi/slug-336.html\u001f/chapter/4",
                    "garbage",
                )
                syncPreferences.pendingDeletedMangaKeys.set(mangaKeys)
                syncPreferences.pendingDeletedChapterKeys.set(chapterKeys)

                val repository = SourceMigrationRepositoryImpl(
                    DatabaseBindings.providesDatabase(driver),
                    lazyOf(driver),
                )
                val migration = HitomiCleanupMigration(repository)
                migration.invoke(MigrationContext(dryrun = false, previousVersion = 90)) shouldBe true

                // Every entry, Hitomi or not, readable or not, keeps its exact stored encoding.
                syncPreferences.pendingDeletedMangaKeys.get() shouldBe mangaKeys
                syncPreferences.pendingDeletedChapterKeys.get() shouldBe chapterKeys

                // A second run changes nothing either.
                migration.invoke(MigrationContext(dryrun = false, previousVersion = 90)) shouldBe true
                syncPreferences.pendingDeletedMangaKeys.get() shouldBe mangaKeys
                syncPreferences.pendingDeletedChapterKeys.get() shouldBe chapterKeys
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `merge keeps the surviving row filter flags and only falls back when they are zero`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                driver.execute(null, "PRAGMA foreign_keys = ON", 0).await()
                driver.execute(null, "DROP TRIGGER IF EXISTS insert_manga_category_update_version", 0).await()
                driver.execute(null, "DROP TRIGGER IF EXISTS insert_manga_track_update_version", 0).await()

                // Gallery 120: the surviving favourite already has filter flags. The duplicate's
                // larger values must not be max-merged over them.
                driver.insertManga(
                    id = 10, sourceId = hitomiA, url = canonical(120),
                    favoriteAt = 1000, favoriteModifiedAt = 500, notes = "",
                    readerFlags = 1, chapterFlags = 2, coverLastModified = 0,
                    lastModifiedAt = 100, version = 1, remoteCover = null,
                )
                driver.insertManga(
                    id = 20, sourceId = hitomiA, url = "/manga/some-slug-120.html",
                    favoriteAt = null, favoriteModifiedAt = null, notes = "",
                    readerFlags = 8, chapterFlags = 4, coverLastModified = 0,
                    lastModifiedAt = 100, version = 1, remoteCover = null,
                )
                // Gallery 121: the survivor has no flags of its own, so the duplicate's fill the gap.
                driver.insertManga(
                    id = 11, sourceId = hitomiA, url = canonical(121),
                    favoriteAt = 1000, favoriteModifiedAt = 500, notes = "",
                    readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
                    lastModifiedAt = 100, version = 1, remoteCover = null,
                )
                driver.insertManga(
                    id = 21, sourceId = hitomiA, url = "/manga/some-slug-121.html",
                    favoriteAt = null, favoriteModifiedAt = null, notes = "",
                    readerFlags = 6, chapterFlags = 9, coverLastModified = 0,
                    lastModifiedAt = 100, version = 1, remoteCover = null,
                )

                val repository = SourceMigrationRepositoryImpl(
                    DatabaseBindings.providesDatabase(driver),
                    lazyOf(driver),
                )
                val migration = HitomiCleanupMigration(repository)
                migration.invoke(MigrationContext(dryrun = false, previousVersion = 90)) shouldBe true

                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 20") shouldBe 0L
                driver.scalarLong("SELECT user_reader_flags FROM manga WHERE id = 10") shouldBe 1L
                driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 10") shouldBe 2L
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 21") shouldBe 0L
                driver.scalarLong("SELECT user_reader_flags FROM manga WHERE id = 11") shouldBe 6L
                driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 11") shouldBe 9L
            } finally {
                driver.close()
            }
        }
    }

    private suspend fun seedDatabase(driver: SqlDriver) {
        driver.execute(
            null,
            "INSERT INTO category(id, name, `order`, flags, hidden, version, uid, last_modified_at, is_syncing) " +
                "VALUES (1, 'Cat 1', 0, 0, 0, 0, 0, 0, 0), (2, 'Cat 2', 1, 0, 0, 0, 0, 0, 0)",
            0,
        ).await()
        driver.execute(
            null,
            "INSERT INTO source_category(id, name, `order`, state_version, state_uid, state_last_modified_at) " +
                "VALUES (1, 'Cat A', 0, 7, 111, 222)",
            0,
        ).await()
        driver.execute(
            null,
            "INSERT INTO source_category_assignment(source_id, category_id) VALUES ($hitomiB, 1)",
            0,
        ).await()
        driver.execute(
            null,
            "INSERT INTO saved_search(_id, source, name, query, filters_json, search_order) " +
                "VALUES (10, $hitomiB, 'saved', 'q', NULL, 0)",
            0,
        ).await()
        driver.execute(
            null,
            "INSERT INTO feed_saved_search(_id, source, saved_search, global, feed_order) " +
                "VALUES (20, $hitomiB, 10, 0, 0)",
            0,
        ).await()

        // Gallery 111 source A: canonical favourite + legacy duplicate with the extra data.
        driver.insertManga(
            id = 10, sourceId = hitomiA, url = canonical(111),
            favoriteAt = 1000, favoriteModifiedAt = 500, notes = "keep note",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 100,
            lastModifiedAt = 100, version = 2, remoteCover = "https://keeper/cover",
        )
        driver.insertManga(
            id = 20, sourceId = hitomiA, url = "/doujinshi/some-slug-111.html",
            favoriteAt = null, favoriteModifiedAt = 300, notes = "old note",
            readerFlags = 4, chapterFlags = 8, coverLastModified = 200,
            lastModifiedAt = 200, version = 5, remoteCover = "https://drop/cover",
            userTitle = "Edited", remoteDescription = "Duplicate description",
        )
        // Gallery 112: a single legacy row, no collision.
        driver.insertManga(
            id = 21, sourceId = hitomiA, url = "/imageset/some-slug-112.html",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 300,
            lastModifiedAt = 400, version = 4, remoteCover = null,
        )
        // Unparseable URL.
        driver.insertManga(
            id = 22, sourceId = hitomiA, url = "/manga/not-a-number.html",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 300, version = 3, remoteCover = null,
        )
        // Gallery 114: two non-favourite legacy forms, the lower id survives.
        driver.insertManga(
            id = 23, sourceId = hitomiA, url = "/cg/slug-114.html",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 300, version = 3, remoteCover = null,
        )
        driver.insertManga(
            id = 24, sourceId = hitomiA, url = "https://www.hitomi.la/reader/slug-114.html?x=1#frag",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 600, version = 6, remoteCover = null,
        )
        // Same gallery 111 under another Hitomi language source: its own favourite + duplicate.
        driver.insertManga(
            id = 30, sourceId = hitomiB, url = "/manga/id-slug-111.html",
            favoriteAt = 2000, favoriteModifiedAt = 400, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 100, version = 2, remoteCover = null,
        )
        driver.insertManga(
            id = 31, sourceId = hitomiB, url = "/imageset/id-slug-111.html",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 200, version = 4, remoteCover = null,
        )
        // Old in-app Hitomi source id still canonicalises but keeps its own source.
        driver.insertManga(
            id = 40, sourceId = oldHitomi, url = "/doujinshi/old-slug-115.html",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 0, version = 0, remoteCover = null,
        )
        // Non-Hitomi rows with Hitomi-looking URLs stay untouched.
        driver.insertManga(
            id = 50, sourceId = 100L, url = "/other/50",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 0, version = 0, remoteCover = null,
        )
        driver.insertManga(
            id = 51, sourceId = 100L, url = "/doujinshi/some-slug-111.html",
            favoriteAt = null, favoriteModifiedAt = null, notes = "",
            readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            lastModifiedAt = 0, version = 0, remoteCover = null,
        )

        // Chapters and history: one colliding chapter and one that only the duplicate had.
        driver.execute(
            null,
            "INSERT INTO chapter(id, manga_id, remote_url, remote_name, remote_scanlators, remote_volume, remote_number, remote_content_access, remote_stats, remote_has_music, remote_order, remote_memo, remote_language, remote_note, user_read, user_bookmark, user_last_page_read, state_date_fetch, last_modified_at, version, is_syncing) " +
                "VALUES " +
                "(100, 10, '/c/1', 'Keep name', '[]', '', '', 0, '{}', 0, 1, CAST('{}' AS BLOB), '', '', 0, 0, 0, 100, 10, 1, 0), " +
                "(101, 20, '/c/1', 'Drop name', '[\"DropTeam\"]', '2', '7.5', 1, '{\"p\":5}', 1, 2, CAST('{\"c\":1}' AS BLOB), 'ja', 'Drop note', 1, 1, 5, 50, 20, 3, 0), " +
                "(102, 20, '/c/2', 'Chapter 2', '[]', '', '2', 0, '{}', 0, 3, CAST('{}' AS BLOB), '', '', 1, 0, 2, 70, 30, 2, 0)",
            0,
        ).await()
        driver.execute(
            null,
            "INSERT INTO history(id, manga_id, chapter_id, read_at, read_duration) VALUES " +
                "(200, 10, 100, 1000, 10), (201, 20, 101, 2000, 20), (202, 20, 102, 3000, 30)",
            0,
        ).await()
        driver.execute(
            null,
            "INSERT INTO excluded_scanlator(manga_id, scanlator) VALUES (10, 'Keep'), (20, 'Drop')",
            0,
        ).await()
        driver.execute(
            null,
            "INSERT INTO manga_category(manga_id, category_id, last_modified_at) VALUES " +
                "(10, 1, 11), (20, 1, 22), (20, 2, 33)",
            0,
        ).await()
        driver.execute(
            null,
            "INSERT INTO manga_track(id, manga_id, tracker_id, remote_id, remote_url, library_id, title, last_read_volume, last_read_chapter, total_volumes, total_chapters, status, score, start_date, finish_date, private) VALUES " +
                "(300, 10, 1, 10, 'https://tracker/10', NULL, 'Title', 0.0, 1.0, 0, 10, 0, 0.0, NULL, NULL, 0), " +
                "(301, 20, 1, 20, 'https://tracker/20', NULL, 'Title', 0.0, 1.0, 0, 10, 0, 0.0, NULL, NULL, 0), " +
                "(302, 20, 2, 30, 'https://tracker/30', NULL, 'Title', 0.0, 1.0, 0, 10, 0, 0.0, NULL, NULL, 0)",
            0,
        ).await()
        driver.execute(
            null,
            "INSERT INTO libraryUpdateError(manga_id, message_id, last_update) VALUES (20, 7, 123)",
            0,
        ).await()
        driver.execute(
            null,
            "INSERT INTO library_removal(manga_id, removed_at) VALUES (20, 777), (24, 888)",
            0,
        ).await()
        driver.execute(
            null,
            "INSERT INTO merge(manga_id, chapter_sort_mode, info_manga_id, copy_read_state) VALUES " +
                "(10, 1, NULL, 0), (20, 2, 50, 1)",
            0,
        ).await()
        driver.execute(
            null,
            "INSERT INTO merged_entry(merge_id, manga_id, fetch_chapter_updates, download_chapters, chapter_priority) VALUES " +
                "(20, 50, 1, 0, 5)",
            0,
        ).await()

        driver.execute(
            null,
            "INSERT INTO pending_history_deletion(id, source_id, manga_url, chapter_url, removed_at_ms) VALUES " +
                "(1, $hitomiA, '${canonical(111)}', '/c/1', 100), " +
                "(2, $hitomiA, '/doujinshi/some-slug-111.html', '/c/1', 300), " +
                "(3, $hitomiA, 'https://www.hitomi.la/imageset/112.html?x=1', '/c/9', 500), " +
                "(4, $hitomiA, '/manga/not-a-number.html', '/c/x', 50), " +
                "(5, $hitomiB, '/manga/id-slug-111.html', '/c/1', 700), " +
                "(6, 100, '/doujinshi/some-slug-111.html', '/c/1', 900), " +
                "(7, $oldHitomi, '/doujinshi/old-slug-115.html', '/c/old', 60)",
            0,
        ).await()
    }

    private suspend fun SqlDriver.insertManga(
        id: Long,
        sourceId: Long,
        url: String,
        favoriteAt: Long?,
        favoriteModifiedAt: Long?,
        notes: String,
        readerFlags: Long,
        chapterFlags: Long,
        coverLastModified: Long,
        lastModifiedAt: Long,
        version: Long,
        remoteCover: String?,
        userTitle: String? = null,
        remoteDescription: String? = null,
    ) {
        execute(
            null,
            """
            INSERT INTO manga(
                id, source_id, remote_url, remote_title, remote_description, remote_status,
                remote_update_strategy, remote_memo, remote_alt_titles, remote_external_links,
                remote_extra_info, remote_trackers, remote_stats, user_notes, user_reader_flags,
                user_chapter_flags, state_chapter_fetch_interval, state_initialized, remote_cover,
                state_cover_last_modified, last_modified_at, version, is_syncing,
                user_favorite_at, favorite_modified_at, user_title
            ) VALUES (
                $id, $sourceId, ${url.quote()}, 'Title', ${remoteDescription.sql()}, 0,
                0, CAST('{}' AS BLOB), '[]', '[]', '[]', '{}', '{}', ${notes.quote()}, $readerFlags,
                $chapterFlags, 0, 1, ${remoteCover.sql()}, $coverLastModified, $lastModifiedAt, $version, 0,
                ${favoriteAt ?: "NULL"}, ${favoriteModifiedAt ?: "NULL"}, ${userTitle.sql()}
            )
            """.trimIndent(),
            0,
        ).await()
    }

    private fun SqlDriver.cleanupSnapshot(): List<String> {
        val manga = scalarRow(
            "SELECT id, source_id, remote_url, version, last_modified_at, user_favorite_at, " +
                "favorite_modified_at, user_notes, user_reader_flags, user_chapter_flags, " +
                "state_cover_last_modified, user_title, remote_description, remote_cover " +
                "FROM manga ORDER BY id",
            14,
        )
        val pending = scalarRow(
            "SELECT id, source_id, manga_url, chapter_url, removed_at_ms FROM pending_history_deletion ORDER BY id",
            5,
        )
        return manga + "|" + pending
    }

    private fun triggerCount(driver: SqlDriver): Long =
        driver.scalarLong(
            "SELECT count(*) FROM sqlite_master WHERE type = 'trigger' AND name IN (" +
                "'update_last_modified_at_mangas', 'update_last_favorited_at_mangas', " +
                "'update_manga_version', 'update_last_modified_at_chapters', " +
                "'update_chapter_and_manga_version', 'insert_manga_category_update_version', " +
                "'delete_manga_category_update_version', 'insert_manga_track_update_version', " +
                "'update_manga_track_update_version', 'delete_manga_track_update_version', " +
                "'insert_source_category_assignment_update_version', " +
                "'delete_source_category_assignment_update_version')",
        ) ?: 0L

    private fun SqlDriver.scalarLong(sql: String): Long? =
        executeQuery(
            null,
            sql,
            { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) else null) },
            0,
        ).value

    private fun SqlDriver.scalarString(sql: String): String? =
        executeQuery(
            null,
            sql,
            { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getString(0) else null) },
            0,
        ).value

    private fun SqlDriver.scalarRow(sql: String, columns: Int): List<String> =
        executeQuery(
            null,
            sql,
            { cursor ->
                val rows = mutableListOf<String>()
                while (cursor.next().value) {
                    rows += (0 until columns).joinToString("|") { index ->
                        cursor.getString(index) ?: "NULL"
                    }
                }
                QueryResult.Value(rows)
            },
            0,
        ).value

    private fun SqlDriver.sourceCategoryState(): List<String> =
        scalarRow(
            "SELECT id, name, `order`, state_version, state_uid, state_last_modified_at, state_is_syncing " +
                "FROM source_category ORDER BY id",
            7,
        )

    private fun String.quote(): String = "'" + replace("'", "''") + "'"

    private fun String?.sql(): String = this?.quote() ?: "NULL"

    private fun canonical(id: Long) = "https://hitomi.la/galleries/$id.html"
}
// KUN <--
