package komikun.hitomi

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.online.all.Hitomi
import exh.source.HITOMI_OLD_ID
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import mihon.core.migration.MigrationContext
import mihon.core.migration.migrations.DelegateHitomiMigration
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.source.SourceMigrationRepositoryImpl

/**
 * The old in-app Hitomi source id (6910) has to move to the delegated Hitomi source even when the
 * delegated source already holds the same gallery, which must merge rather than abort on
 * `UNIQUE(source_id, remote_url)`. The legacy database upgrade carries the same merge for rows in
 * the delegated ids; this pins the app migration's move, its child/user-field preservation and the
 * saved search, feed and pinned-source handling.
 */
class DelegateHitomiMigrationTest {

    private val delegatedId = Hitomi.HITOMI_SOURCE_IDS.first()

    @Test
    fun `the old hitomi source moves to the delegated source merging collisions and keeping data`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                tachiyomi.data.Database.Schema.create(driver).await()
                driver.execute(null, "PRAGMA foreign_keys = ON", 0).await()
                // Seeding manga_category/manga_track with these triggers live would bump version
                // and, through update_last_modified_at_mangas, stamp last_modified_at on the seed
                // rows before the migration runs. The migration drops and recreates them itself.
                driver.execute(null, "DROP TRIGGER IF EXISTS insert_manga_category_update_version", 0).await()
                driver.execute(null, "DROP TRIGGER IF EXISTS insert_manga_track_update_version", 0).await()
                // Seeding a favourite row whose favorite_modified_at is still NULL must not be
                // stamped by the insert trigger before the migration under test runs.
                driver.execute(null, "DROP TRIGGER IF EXISTS insert_last_favorited_at_mangas", 0).await()

                driver.execute(
                    null,
                    "INSERT INTO category(id, name, `order`, flags, hidden, version, uid, last_modified_at, is_syncing) " +
                        "VALUES (1, 'Cat 1', 0, 0, 0, 0, 0, 0, 0), (2, 'Cat 2', 1, 0, 0, 0, 0, 0, 0)",
                    0,
                ).await()

                // Gallery 111: old row is the favourite (so it is the survivor) and the delegated
                // row is the non-favourite duplicate.
                driver.insertManga(
                    id = 1, sourceId = HITOMI_OLD_ID, url = "/manga/old-slug-111.html",
                    favoriteAt = 1000, favoriteModifiedAt = 500, notes = "old note",
                    readerFlags = 0, chapterFlags = 0, coverLastModified = 100,
                    lastModifiedAt = 100, version = 2, remoteCover = "https://keeper/cover",
                    remoteAuthor = "", remoteArtist = "", remoteDescription = "",
                    remoteGenre = "[]", remoteAltTitles = """["Keep alt"]""",
                    remoteBanner = "https://keeper/banner", remoteLanguage = "keep-lang",
                    remoteExtraInfo = """["keep-extra"]""",
                    remoteTrackers = """{"keep":"t"}""",
                    remoteStats = """{"keep":9}""",
                )
                driver.insertManga(
                    id = 2, sourceId = delegatedId, url = canonical(111),
                    favoriteAt = null, favoriteModifiedAt = 300, notes = "",
                    readerFlags = 4, chapterFlags = 8, coverLastModified = 200,
                    lastModifiedAt = 200, version = 5, remoteCover = "https://drop/cover",
                    userTitle = "Edited",
                    remoteAuthor = "Drop author", remoteArtist = "Drop artist",
                    remoteDescription = "Duplicate description",
                    remoteGenre = """["Action"]""",
                    remoteMemo = """{"meta":1}""",
                    remoteBanner = "https://banner",
                    remoteLanguage = "ja",
                    remoteExternalLinks = """[{"url":"e"}]""",
                    remoteExtraInfo = """["x"]""",
                    remoteTrackers = """{"t":"1"}""",
                    remoteStats = """{"views":9}""",
                )

                // Gallery 222: only the old source has it.
                driver.insertManga(
                    id = 3, sourceId = HITOMI_OLD_ID, url = "/manga/222.html",
                    favoriteAt = null, favoriteModifiedAt = null, notes = "",
                    readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
                    lastModifiedAt = 0, version = 0, remoteCover = null,
                )

                // Gallery 333: the delegated row is the favourite; the old row carries a chapter,
                // history, a category, a track and a merge parent with a child entry.
                driver.insertManga(
                    id = 4, sourceId = delegatedId, url = canonical(333),
                    favoriteAt = 4000, favoriteModifiedAt = 700, notes = "target note",
                    readerFlags = 1, chapterFlags = 2, coverLastModified = 400,
                    lastModifiedAt = 400, version = 6, remoteCover = "https://target/cover",
                )
                driver.insertManga(
                    id = 5, sourceId = HITOMI_OLD_ID, url = "/manga/slug-333.html",
                    favoriteAt = null, favoriteModifiedAt = 200, notes = "old note",
                    readerFlags = 16, chapterFlags = 32, coverLastModified = 500,
                    lastModifiedAt = 500, version = 3, remoteCover = "https://old/cover",
                    userTitle = "Old edit",
                )
                // A child of the old row's merge.
                driver.insertManga(
                    id = 7, sourceId = 100L, url = "/other/7",
                    favoriteAt = null, favoriteModifiedAt = null, notes = "",
                    readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
                    lastModifiedAt = 0, version = 0, remoteCover = null,
                )

                // Gallery 444: the surviving favourite has no favorite_modified_at yet while the
                // duplicate carries one; the merge must keep that timestamp rather than stamping now.
                driver.insertManga(
                    id = 8, sourceId = delegatedId, url = canonical(444),
                    favoriteAt = 3000, favoriteModifiedAt = null, notes = "",
                    readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
                    lastModifiedAt = 0, version = 0, remoteCover = null,
                )
                driver.insertManga(
                    id = 9, sourceId = HITOMI_OLD_ID, url = "/manga/slug-444.html",
                    favoriteAt = null, favoriteModifiedAt = 650, notes = "",
                    readerFlags = 0, chapterFlags = 0, coverLastModified = 0,
                    lastModifiedAt = 0, version = 0, remoteCover = null,
                )

                driver.execute(
                    null,
                    "INSERT INTO chapter(id, manga_id, remote_url, remote_name, remote_scanlators, remote_volume, remote_number, remote_content_access, remote_stats, remote_has_music, remote_order, remote_memo, remote_language, remote_note, user_read, user_bookmark, user_last_page_read, state_date_fetch, last_modified_at, version, is_syncing) " +
                        "VALUES (100, 5, '/chapter/1', 'Chapter', '[]', '', '1', 0, '{}', 0, 1, CAST('{}' AS BLOB), '', '', 1, 1, 7, 80, 0, 1, 0)",
                    0,
                ).await()
                // Colliding chapters for gallery 111: the surviving chapter's fetch date must win
                // over the duplicate's zero placeholder instead of being reset to 0, while the
                // survivor's empty metadata fields fall back to the duplicate's values.
                driver.execute(
                    null,
                    "INSERT INTO chapter(id, manga_id, remote_url, remote_name, remote_scanlators, remote_volume, remote_number, remote_content_access, remote_stats, remote_has_music, remote_order, remote_memo, remote_language, remote_note, user_read, user_bookmark, user_last_page_read, state_date_fetch, last_modified_at, version, is_syncing) " +
                        "VALUES (101, 1, '/chapter/collide', 'Keep name', '[]', '', '', 0, '{}', 0, 1, CAST('{}' AS BLOB), '', '', 0, 0, 0, 100, 0, 1, 0), " +
                        "(102, 2, '/chapter/collide', 'Drop name', '[\"DropTeam\"]', '2', '7.5', 1, '{\"p\":5}', 1, 2, CAST('{\"c\":1}' AS BLOB), 'ja', 'Drop note', 1, 1, 3, 0, 0, 2, 0)",
                    0,
                ).await()
                driver.execute(
                    null,
                    "INSERT INTO history(id, manga_id, chapter_id, read_at, read_duration) VALUES " +
                        "(200, 5, 100, 5000, 50), " +
                        "(201, 1, 101, 4000, 10), " +
                        "(202, 2, 102, 6000, 20)",
                    0,
                ).await()
                driver.execute(
                    null,
                    "INSERT INTO manga_category(manga_id, category_id, last_modified_at) VALUES (4, 2, 10), (5, 1, 12)",
                    0,
                ).await()
                driver.execute(
                    null,
                    "INSERT INTO manga_track(id, manga_id, tracker_id, remote_id, remote_url, library_id, title, last_read_volume, last_read_chapter, total_volumes, total_chapters, status, score, start_date, finish_date, private) " +
                        "VALUES (300, 5, 1, 99, 'https://tracker/99', NULL, 'Title', 0.0, 1.0, 0, 10, 0, 0.0, NULL, NULL, 0)",
                    0,
                ).await()
                driver.execute(
                    null,
                    "INSERT INTO merge(manga_id, chapter_sort_mode, info_manga_id, copy_read_state) VALUES " +
                        "(1, 1, NULL, 0), (2, 2, 7, 1), (5, 2, 7, 1)",
                    0,
                ).await()
                driver.execute(
                    null,
                    "INSERT INTO merged_entry(merge_id, manga_id, fetch_chapter_updates, download_chapters, chapter_priority) " +
                        "VALUES (5, 7, 1, 0, 3)",
                    0,
                ).await()

                // Queued history tombstones and source categories keyed on the old source id.
                driver.execute(
                    null,
                    "INSERT INTO pending_history_deletion(source_id, manga_url, chapter_url, removed_at_ms) VALUES " +
                        "($HITOMI_OLD_ID, '/manga/old-slug-111.html', '/chapter/1', 100), " +
                        "($delegatedId, '${canonical(111)}', '/chapter/1', 250), " +
                        "($HITOMI_OLD_ID, '/manga/222.html', '/chapter/8', 300), " +
                        "($HITOMI_OLD_ID, '/manga/gone-999.html', '/c/999', 50)",
                    0,
                ).await()
                driver.execute(
                    null,
                    "INSERT INTO source_category(id, name, `order`, state_version, state_uid, state_last_modified_at) " +
                        "VALUES (1, 'Cat A', 0, 7, 111, 222), (2, 'Cat B', 1, 5, 333, 444)",
                    0,
                ).await()
                driver.execute(
                    null,
                    "INSERT INTO source_category_assignment(source_id, category_id) VALUES " +
                        "($HITOMI_OLD_ID, 1), ($delegatedId, 1), ($HITOMI_OLD_ID, 2)",
                    0,
                ).await()
                val categoryStateBefore = driver.sourceCategoryState()

                // Saved searches: one colliding name and one unique; their feeds follow them.
                driver.execute(
                    null,
                    "INSERT INTO saved_search(_id, source, name, query, filters_json, search_order) " +
                        "VALUES (10, $HITOMI_OLD_ID, 'dup', 'old', NULL, 0), " +
                        "(11, $delegatedId, 'dup', 'target', NULL, 0), " +
                        "(12, $HITOMI_OLD_ID, 'unique', 'u', NULL, 0)",
                    0,
                ).await()
                driver.execute(
                    null,
                    "INSERT INTO feed_saved_search(_id, source, saved_search, global, feed_order) " +
                        "VALUES (20, $HITOMI_OLD_ID, 10, 0, 0), (21, $HITOMI_OLD_ID, 12, 0, 1)",
                    0,
                ).await()

                driver.execute(
                    null,
                    "CREATE TRIGGER insert_last_favorited_at_mangas AFTER INSERT ON manga " +
                        "WHEN new.user_favorite_at IS NOT NULL AND new.favorite_modified_at IS NULL " +
                        "BEGIN UPDATE manga SET favorite_modified_at = strftime('%s', 'now') WHERE id = new.id; END",
                    0,
                ).await()

                val store = InMemoryPreferenceStore()
                val preferences = SourcePreferences(store)
                preferences.pinnedSources.set(setOf(HITOMI_OLD_ID.toString(), "123"))

                val repository = SourceMigrationRepositoryImpl(
                    DatabaseBindings.providesDatabase(driver),
                    lazyOf(driver),
                )
                val migration = DelegateHitomiMigration(
                    sourceMigrationRepository = repository,
                    sourcePreferences = preferences,
                )
                migration.invoke(MigrationContext(dryrun = false, previousVersion = 89)) shouldBe true

                // Nothing remains under the old source id.
                driver.scalarLong("SELECT count(*) FROM manga WHERE source_id = $HITOMI_OLD_ID") shouldBe 0L
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 2") shouldBe 0L
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 5") shouldBe 0L

                // Gallery 111: the favourite old row survived and absorbed the duplicate's fields.
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 1") shouldBe canonical(111)
                driver.scalarLong("SELECT source_id FROM manga WHERE id = 1") shouldBe delegatedId
                driver.scalarLong("SELECT user_favorite_at FROM manga WHERE id = 1") shouldBe 1000L
                driver.scalarLong("SELECT favorite_modified_at FROM manga WHERE id = 1") shouldBe 500L
                driver.scalarString("SELECT user_notes FROM manga WHERE id = 1") shouldBe "old note"
                driver.scalarLong("SELECT user_reader_flags FROM manga WHERE id = 1") shouldBe 4L
                driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 1") shouldBe 8L
                driver.scalarLong("SELECT state_cover_last_modified FROM manga WHERE id = 1") shouldBe 200L
                driver.scalarString("SELECT user_title FROM manga WHERE id = 1") shouldBe "Edited"
                driver.scalarLong("SELECT version FROM manga WHERE id = 1") shouldBe 5L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 1") shouldBe 200L
                driver.scalarLong("SELECT count(*) FROM chapter WHERE id = 101") shouldBe 1L
                driver.scalarLong("SELECT state_date_fetch FROM chapter WHERE id = 101") shouldBe 100L
                driver.scalarLong("SELECT user_read FROM chapter WHERE id = 101") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM chapter WHERE id = 102") shouldBe 0L
                driver.scalarString("SELECT remote_name FROM chapter WHERE id = 101") shouldBe "Keep name"
                driver.scalarString("SELECT remote_scanlators FROM chapter WHERE id = 101") shouldBe """["DropTeam"]"""
                driver.scalarString("SELECT remote_volume FROM chapter WHERE id = 101") shouldBe "2"
                driver.scalarString("SELECT remote_number FROM chapter WHERE id = 101") shouldBe "7.5"
                driver.scalarString("SELECT remote_language FROM chapter WHERE id = 101") shouldBe "ja"
                driver.scalarString("SELECT remote_note FROM chapter WHERE id = 101") shouldBe "Drop note"
                driver.scalarLong("SELECT remote_order FROM chapter WHERE id = 101") shouldBe 1L
                driver.scalarString("SELECT CAST(remote_memo AS TEXT) FROM chapter WHERE id = 101") shouldBe """{"c":1}"""
                driver.scalarLong("SELECT remote_content_access FROM chapter WHERE id = 101") shouldBe 0L
                driver.scalarString("SELECT remote_stats FROM chapter WHERE id = 101") shouldBe """{"p":5}"""
                driver.scalarLong("SELECT remote_has_music FROM chapter WHERE id = 101") shouldBe 1L

                // Empty survivor metadata falls back to the duplicate, while a non-empty
                // survivor value stays authoritative.
                driver.scalarString("SELECT remote_description FROM manga WHERE id = 1") shouldBe "Duplicate description"
                driver.scalarString("SELECT remote_author FROM manga WHERE id = 1") shouldBe "Drop author"
                driver.scalarString("SELECT remote_artist FROM manga WHERE id = 1") shouldBe "Drop artist"
                driver.scalarString("SELECT remote_genre FROM manga WHERE id = 1") shouldBe """["Action"]"""
                driver.scalarString("SELECT CAST(remote_memo AS TEXT) FROM manga WHERE id = 1") shouldBe """{"meta":1}"""
                driver.scalarString("SELECT remote_external_links FROM manga WHERE id = 1") shouldBe """[{"url":"e"}]"""
                driver.scalarString("SELECT remote_alt_titles FROM manga WHERE id = 1") shouldBe """["Keep alt"]"""
                driver.scalarString("SELECT remote_banner FROM manga WHERE id = 1") shouldBe "https://keeper/banner"
                driver.scalarString("SELECT remote_language FROM manga WHERE id = 1") shouldBe "keep-lang"
                driver.scalarString("SELECT remote_extra_info FROM manga WHERE id = 1") shouldBe """["keep-extra"]"""
                driver.scalarString("SELECT remote_trackers FROM manga WHERE id = 1") shouldBe """{"keep":"t"}"""
                driver.scalarString("SELECT remote_stats FROM manga WHERE id = 1") shouldBe """{"keep":9}"""
                // A survivor and duplicate merge row collide: the survivor keeps its sort mode,
                // takes the duplicate's unset info entry and stays copy-read-state enabled.
                driver.scalarLong("SELECT count(*) FROM merge WHERE manga_id = 1") shouldBe 1L
                driver.scalarLong("SELECT chapter_sort_mode FROM merge WHERE manga_id = 1") shouldBe 1L
                driver.scalarLong("SELECT info_manga_id FROM merge WHERE manga_id = 1") shouldBe 7L
                driver.scalarLong("SELECT copy_read_state FROM merge WHERE manga_id = 1") shouldBe 1L

                // Gallery 222 moved without a collision.
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 3") shouldBe canonical(222)
                driver.scalarLong("SELECT source_id FROM manga WHERE id = 3") shouldBe delegatedId
                driver.scalarLong("SELECT version FROM manga WHERE id = 3") shouldBe 0L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 3") shouldBe 0L

                // Gallery 444 kept the duplicate's favorite_modified_at instead of a fresh stamp.
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 8") shouldBe canonical(444)
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 9") shouldBe 0L
                driver.scalarLong("SELECT favorite_modified_at FROM manga WHERE id = 8") shouldBe 650L

                // KUN -->
                // Gallery 333: the favourite delegated row survived and took the old row's fields
                // and children, but kept its own non-zero filter flags.
                // KUN <--
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 4") shouldBe canonical(333)
                driver.scalarLong("SELECT source_id FROM manga WHERE id = 4") shouldBe delegatedId
                driver.scalarLong("SELECT user_favorite_at FROM manga WHERE id = 4") shouldBe 4000L
                driver.scalarLong("SELECT favorite_modified_at FROM manga WHERE id = 4") shouldBe 700L
                driver.scalarString("SELECT user_notes FROM manga WHERE id = 4") shouldBe "target note"
                // KUN -->
                driver.scalarLong("SELECT user_reader_flags FROM manga WHERE id = 4") shouldBe 1L
                driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 4") shouldBe 2L
                // KUN <--
                driver.scalarLong("SELECT state_cover_last_modified FROM manga WHERE id = 4") shouldBe 500L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 4") shouldBe 500L
                driver.scalarLong("SELECT version FROM manga WHERE id = 4") shouldBe 6L
                driver.scalarString("SELECT user_title FROM manga WHERE id = 4") shouldBe "Old edit"
                driver.scalarLong("SELECT count(*) FROM chapter WHERE id = 100 AND manga_id = 4") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM history WHERE id = 200 AND manga_id = 4") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM manga_category WHERE manga_id = 4") shouldBe 2L
                driver.scalarLong("SELECT count(*) FROM manga_track WHERE manga_id = 4 AND tracker_id = 1") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM merge WHERE manga_id = 4 AND chapter_sort_mode = 2") shouldBe 1L
                driver.scalarLong("SELECT copy_read_state FROM merge WHERE manga_id = 4") shouldBe 1L
                driver.scalarLong("SELECT info_manga_id FROM merge WHERE manga_id = 4") shouldBe 7L
                driver.scalarLong("SELECT count(*) FROM merge WHERE manga_id = 5") shouldBe 0L
                driver.scalarLong("SELECT count(*) FROM merged_entry WHERE merge_id = 4 AND manga_id = 7") shouldBe 1L

                // A colliding history entry merges the latest read time and sums the durations.
                driver.scalarLong("SELECT read_at FROM history WHERE id = 201") shouldBe 6000L
                driver.scalarLong("SELECT read_duration FROM history WHERE id = 201") shouldBe 30L
                driver.scalarLong("SELECT count(*) FROM history WHERE id = 202") shouldBe 0L

                // Pre-90 pending history tombstones stay opaque: the old migration must not move,
                // canonicalise or fold identities whose provenance was lost before the fix.
                driver.scalarLong("SELECT count(*) FROM pending_history_deletion") shouldBe 4L
                driver.scalarLong("SELECT count(*) FROM pending_history_deletion WHERE source_id = $HITOMI_OLD_ID") shouldBe 3L
                driver.scalarLong("SELECT count(*) FROM pending_history_deletion WHERE source_id = $delegatedId") shouldBe 1L
                driver.scalarLong(
                    "SELECT count(*) FROM pending_history_deletion WHERE source_id = $HITOMI_OLD_ID " +
                        "AND manga_url = '/manga/old-slug-111.html' AND chapter_url = '/chapter/1' AND removed_at_ms = 100",
                ) shouldBe 1L
                driver.scalarLong(
                    "SELECT count(*) FROM pending_history_deletion WHERE source_id = $delegatedId " +
                        "AND manga_url = '${canonical(111)}' AND chapter_url = '/chapter/1' AND removed_at_ms = 250",
                ) shouldBe 1L
                driver.scalarLong(
                    "SELECT count(*) FROM pending_history_deletion WHERE source_id = $HITOMI_OLD_ID " +
                        "AND manga_url = '/manga/222.html' AND chapter_url = '/chapter/8' AND removed_at_ms = 300",
                ) shouldBe 1L
                driver.scalarLong(
                    "SELECT count(*) FROM pending_history_deletion WHERE source_id = $HITOMI_OLD_ID " +
                        "AND manga_url = '/manga/gone-999.html' AND chapter_url = '/c/999' AND removed_at_ms = 50",
                ) shouldBe 1L

                // Source category assignments move with collision handling and keep the category
                // sync state untouched (the assignment triggers must not bump state_version).
                driver.scalarLong("SELECT count(*) FROM source_category_assignment WHERE source_id = $HITOMI_OLD_ID") shouldBe 0L
                driver.scalarLong("SELECT count(*) FROM source_category_assignment WHERE source_id = $delegatedId") shouldBe 2L
                driver.scalarLong(
                    "SELECT count(*) FROM source_category_assignment WHERE source_id = $delegatedId " +
                        "AND category_id IN (1, 2)",
                ) shouldBe 2L
                driver.sourceCategoryState() shouldBe categoryStateBefore

                // Saved searches and feeds moved, with the colliding search's feed repointed.
                driver.scalarLong("SELECT count(*) FROM saved_search WHERE _id = 10") shouldBe 0L
                driver.scalarLong("SELECT source FROM saved_search WHERE _id = 11") shouldBe delegatedId
                driver.scalarLong("SELECT source FROM saved_search WHERE _id = 12") shouldBe delegatedId
                driver.scalarLong("SELECT saved_search FROM feed_saved_search WHERE _id = 20") shouldBe 11L
                driver.scalarLong("SELECT source FROM feed_saved_search WHERE _id = 20") shouldBe delegatedId
                driver.scalarLong("SELECT saved_search FROM feed_saved_search WHERE _id = 21") shouldBe 12L
                driver.scalarLong("SELECT source FROM feed_saved_search WHERE _id = 21") shouldBe delegatedId

                // The pinned source preference follows the same move.
                preferences.pinnedSources.get() shouldBe setOf(delegatedId.toString(), "123")

                // Every dropped sync trigger (including the favorite timestamp and source-category
                // assignment ones) is recreated.
                driver.scalarLong(
                    "SELECT count(*) FROM sqlite_master WHERE type = 'trigger' AND name IN (" +
                        "'update_last_modified_at_mangas', 'update_last_favorited_at_mangas', " +
                        "'update_manga_version', 'update_last_modified_at_chapters', " +
                        "'update_chapter_and_manga_version', 'insert_manga_category_update_version', " +
                        "'delete_manga_category_update_version', 'insert_manga_track_update_version', " +
                        "'update_manga_track_update_version', 'delete_manga_track_update_version', " +
                        "'insert_source_category_assignment_update_version', " +
                        "'delete_source_category_assignment_update_version')",
                ) shouldBe 12L

                // Running the migration again is a no-op: no sync state or row metadata moves.
                val categoryStateAfterMigration = driver.sourceCategoryState()
                repository.migrateHitomiSource(newId = delegatedId, oldId = HITOMI_OLD_ID)
                driver.sourceCategoryState() shouldBe categoryStateAfterMigration
                driver.scalarLong("SELECT version FROM manga WHERE id = 1") shouldBe 5L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 1") shouldBe 200L
                driver.scalarLong("SELECT count(*) FROM pending_history_deletion") shouldBe 4L
                driver.scalarLong("SELECT count(*) FROM pending_history_deletion WHERE source_id = $delegatedId") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM saved_search WHERE _id = 11") shouldBe 1L
                driver.scalarLong(
                    "SELECT count(*) FROM sqlite_master WHERE type = 'trigger' AND name IN (" +
                        "'insert_source_category_assignment_update_version', " +
                        "'delete_source_category_assignment_update_version')",
                ) shouldBe 2L

                // Post-migration edits still stamp/version through the recreated triggers.
                driver.execute(null, "UPDATE manga SET remote_description = 'changed' WHERE id = 4", 0).await()
                ((driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 4") ?: 0) > 500L) shouldBe true
                driver.scalarLong("SELECT version FROM manga WHERE id = 4") shouldBe 7L
                driver.execute(null, "UPDATE manga SET user_favorite_at = 1000 WHERE id = 3", 0).await()
                ((driver.scalarLong("SELECT favorite_modified_at FROM manga WHERE id = 3") ?: 0) > 0L) shouldBe true

                // Assignment edits still bump the category state version through the recreated trigger.
                val categoryVersionBefore = driver.scalarLong("SELECT state_version FROM source_category WHERE id = 2")!!
                driver.execute(
                    null,
                    "DELETE FROM source_category_assignment WHERE source_id = $delegatedId AND category_id = 2",
                    0,
                ).await()
                driver.scalarLong("SELECT state_version FROM source_category WHERE id = 2") shouldBe categoryVersionBefore + 1

                driver.foreignKeyViolations() shouldBe 0L
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `migrateHitomiSource keeps pending history tombstones opaque unless explicitly asked to rewrite`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                tachiyomi.data.Database.Schema.create(driver).await()
                driver.execute(
                    null,
                    "INSERT INTO pending_history_deletion(source_id, manga_url, chapter_url, removed_at_ms) VALUES " +
                        "($HITOMI_OLD_ID, '/manga/slug-777.html', '/c/777', 777), " +
                        "(100, '/manga/other.html', '/c/other', 888)",
                    0,
                ).await()
                val repository = SourceMigrationRepositoryImpl(
                    DatabaseBindings.providesDatabase(driver),
                    lazyOf(driver),
                )

                repository.migrateHitomiSource(newId = delegatedId, oldId = HITOMI_OLD_ID)

                driver.scalarLong("SELECT count(*) FROM pending_history_deletion") shouldBe 2L
                driver.scalarLong(
                    "SELECT count(*) FROM pending_history_deletion WHERE source_id = $HITOMI_OLD_ID " +
                        "AND manga_url = '/manga/slug-777.html' AND removed_at_ms = 777",
                ) shouldBe 1L
                driver.scalarLong(
                    "SELECT count(*) FROM pending_history_deletion WHERE source_id = 100 " +
                        "AND manga_url = '/manga/other.html' AND removed_at_ms = 888",
                ) shouldBe 1L

                // An explicit opt-in still folds the tombstone onto the target canonical identity.
                repository.migrateHitomiSource(
                    newId = delegatedId,
                    oldId = HITOMI_OLD_ID,
                    rewritePendingHistory = true,
                )
                driver.scalarLong("SELECT count(*) FROM pending_history_deletion") shouldBe 2L
                driver.scalarLong(
                    "SELECT count(*) FROM pending_history_deletion WHERE source_id = $delegatedId " +
                        "AND manga_url = '${canonical(777)}' AND chapter_url = '/c/777' AND removed_at_ms = 777",
                ) shouldBe 1L
                driver.scalarLong(
                    "SELECT count(*) FROM pending_history_deletion WHERE source_id = 100 " +
                        "AND manga_url = '/manga/other.html' AND removed_at_ms = 888",
                ) shouldBe 1L
            } finally {
                driver.close()
            }
        }
    }

    private fun canonical(id: Long) = "https://hitomi.la/galleries/$id.html"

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
        remoteAuthor: String? = null,
        remoteArtist: String? = null,
        remoteDescription: String? = null,
        remoteGenre: String? = null,
        remoteMemo: String = "{}",
        remoteAltTitles: String = "[]",
        remoteBanner: String? = null,
        remoteLanguage: String? = null,
        remoteExternalLinks: String = "[]",
        remoteExtraInfo: String = "[]",
        remoteTrackers: String = "{}",
        remoteStats: String = "{}",
    ) {
        execute(
            null,
            """
            INSERT INTO manga(
                id, source_id, remote_url, remote_title, remote_author, remote_artist,
                remote_description, remote_genre, remote_status,
                remote_update_strategy, remote_memo, remote_alt_titles, remote_banner,
                remote_language, remote_external_links, remote_extra_info, remote_trackers,
                remote_stats, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized, remote_cover,
                state_cover_last_modified, last_modified_at, version, is_syncing,
                user_favorite_at, favorite_modified_at, user_title
            ) VALUES (
                $id, $sourceId, '${url.replace("'", "''")}', 'Title',
                ${remoteAuthor.sql()}, ${remoteArtist.sql()},
                ${remoteDescription.sql()}, ${remoteGenre.sql()}, 0, 0,
                CAST('${remoteMemo.replace("'", "''")}' AS BLOB),
                '${remoteAltTitles.replace("'", "''")}',
                ${remoteBanner.sql()}, ${remoteLanguage.sql()},
                '${remoteExternalLinks.replace("'", "''")}',
                '${remoteExtraInfo.replace("'", "''")}',
                '${remoteTrackers.replace("'", "''")}',
                '${remoteStats.replace("'", "''")}',
                '${notes.replace("'", "''")}', $readerFlags, $chapterFlags,
                0, 1, ${remoteCover?.let { "'${it.replace("'", "''")}'" } ?: "NULL"},
                $coverLastModified, $lastModifiedAt, $version, 0,
                ${favoriteAt ?: "NULL"}, ${favoriteModifiedAt ?: "NULL"},
                ${userTitle?.let { "'${it.replace("'", "''")}'" } ?: "NULL"}
            )
            """.trimIndent(),
            0,
        ).await()
    }

    private fun String?.sql(): String = this?.let { "'${it.replace("'", "''")}'" } ?: "NULL"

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

    private fun SqlDriver.sourceCategoryState(): List<String> =
        executeQuery(
            null,
            "SELECT id, name, `order`, state_version, state_uid, state_last_modified_at, state_is_syncing " +
                "FROM source_category ORDER BY id",
            { cursor ->
                val rows = mutableListOf<String>()
                while (cursor.next().value) {
                    rows += listOf(
                        cursor.getLong(0),
                        cursor.getString(1),
                        cursor.getLong(2),
                        cursor.getLong(3),
                        cursor.getLong(4),
                        cursor.getLong(5),
                        cursor.getLong(6),
                    ).joinToString("|")
                }
                QueryResult.Value(rows.toList())
            },
            0,
        ).value

    private fun SqlDriver.foreignKeyViolations(): Long =
        executeQuery(
            null,
            "PRAGMA foreign_key_check",
            { cursor ->
                var count = 0L
                while (cursor.next().value) count++
                QueryResult.Value(count)
            },
            0,
        ).value
}
