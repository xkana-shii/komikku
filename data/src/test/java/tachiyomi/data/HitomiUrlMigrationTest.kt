// KUN -->
package tachiyomi.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * `75.sqm` canonicalises every Hitomi URL form to the gallery URL and merges the rows that collide
 * on `(source_id, remote_url)`. The seed is the version-72 schema (49.db migrated through 71.sqm),
 * so the migration runs against the real tables, triggers and unique constraints; the upstream
 * 72.sqm-74.sqm migrations run on the seeded rows before 75.sqm does.
 */
class HitomiUrlMigrationTest {

    @Test
    fun `legacy hitomi urls are canonicalised and colliding rows merge with their data`() {
        runBlocking {
            val dbFile = Files.createTempFile("komikku-hitomi-url-migration-test", ".db")
            Files.copy(Path.of("src/main/sqldelight/49.db"), dbFile, REPLACE_EXISTING)
            val driver = JdbcSqliteDriver("jdbc:sqlite:$dbFile")
            try {
                Database.Schema.migrate(driver, 49L, 72L).await()

                // The insert triggers would bump the seed rows' version and, through
                // update_last_modified_at_mangas, stamp last_modified_at before the migration
                // under test runs. 75.sqm drops and recreates them, which is asserted below.
                driver.execute(null, "DROP TRIGGER IF EXISTS insert_manga_category_update_version", 0).await()
                driver.execute(null, "DROP TRIGGER IF EXISTS insert_manga_track_update_version", 0).await()
                // Seeding a favourite row whose favorite_modified_at is still NULL must not be
                // stamped by the insert trigger before the migration runs.
                driver.execute(null, "DROP TRIGGER IF EXISTS insert_last_favorited_at_mangas", 0).await()

                // The favourite row already carries the canonical URL; the non-favourite is the
                // listing form of the same gallery and holds fields/chapters the favourite lacks.
                driver.insertManga(
                    id = 10,
                    sourceId = HITOMI_ID,
                    url = canonical(1001),
                    favoriteAt = 1000,
                    favoriteModifiedAt = 500,
                    notes = "",
                    readerFlags = 0,
                    chapterFlags = 0,
                    coverLastModified = 100,
                    lastModifiedAt = 100,
                    version = 2,
                    remoteCover = "https://keeper/cover",
                )
                driver.insertManga(
                    id = 20,
                    sourceId = HITOMI_ID,
                    url = "/manga/some-slug-1001.html",
                    favoriteAt = null,
                    favoriteModifiedAt = 300,
                    notes = "old note",
                    readerFlags = 4,
                    chapterFlags = 8,
                    coverLastModified = 200,
                    lastModifiedAt = 200,
                    version = 5,
                    remoteCover = "https://drop/cover",
                    userTitle = "Edited",
                )
                // URL-import form with query and fragment, alone in its group.
                driver.insertManga(
                    id = 30,
                    sourceId = HITOMI_ID,
                    url = "https://www.hitomi.la/manga/1002.html?x=1#frag",
                    favoriteAt = 1500,
                    favoriteModifiedAt = 600,
                    notes = "",
                    readerFlags = 0,
                    chapterFlags = 0,
                    coverLastModified = 300,
                    lastModifiedAt = 300,
                    version = 1,
                    remoteCover = null,
                )
                // Malformed/unknown URL is left exactly as it is.
                driver.insertManga(
                    id = 40,
                    sourceId = HITOMI_ID,
                    url = "/manga/not-a-number.html",
                    favoriteAt = null,
                    favoriteModifiedAt = null,
                    notes = "",
                    readerFlags = 0,
                    chapterFlags = 0,
                    coverLastModified = 0,
                    lastModifiedAt = 0,
                    version = 0,
                    remoteCover = null,
                )
                // Dot-slug URL form colliding with a canonical favourite whose
                // favorite_modified_at is still NULL: the merge must keep the duplicate's
                // timestamp instead of stamping `now` through the trigger.
                driver.insertManga(
                    id = 70,
                    sourceId = HITOMI_ID,
                    url = canonical(1003),
                    favoriteAt = 1200,
                    favoriteModifiedAt = null,
                    notes = "",
                    readerFlags = 0,
                    chapterFlags = 0,
                    coverLastModified = 0,
                    lastModifiedAt = 0,
                    version = 0,
                    remoteCover = null,
                )
                driver.insertManga(
                    id = 80,
                    sourceId = HITOMI_ID,
                    url = "/manga/foo.bar-1003.html",
                    favoriteAt = null,
                    favoriteModifiedAt = 650,
                    notes = "",
                    readerFlags = 0,
                    chapterFlags = 0,
                    coverLastModified = 0,
                    lastModifiedAt = 0,
                    version = 0,
                    remoteCover = null,
                )
                // A non-Hitomi source with the same path must never be rewritten.
                driver.insertManga(
                    id = 50,
                    sourceId = 100L,
                    url = "/manga/some-slug-1001.html",
                    favoriteAt = null,
                    favoriteModifiedAt = null,
                    notes = "",
                    readerFlags = 0,
                    chapterFlags = 0,
                    coverLastModified = 0,
                    lastModifiedAt = 0,
                    version = 0,
                    remoteCover = null,
                )

                driver.execute(
                    null,
                    "INSERT INTO category(id, name, `order`, flags, hidden, version, uid, last_modified_at, is_syncing) " +
                        "VALUES (1, 'Cat 1', 0, 0, 0, 0, 0, 0, 0), (2, 'Cat 2', 1, 0, 0, 0, 0, 0, 0)",
                    0,
                ).await()
                driver.execute(
                    null,
                    "INSERT INTO manga_category(manga_id, category_id, last_modified_at) " +
                        "VALUES (10, 1, 11), (20, 1, 22), (20, 2, 33)",
                    0,
                ).await()

                driver.insertChapter(id = 100, mangaId = 10, url = "/chapter/1", read = 0, bookmark = 0, lastPageRead = 0, dateFetch = 100, lastModifiedAt = 10, version = 1)
                driver.insertChapter(id = 101, mangaId = 20, url = "/chapter/1", read = 1, bookmark = 1, lastPageRead = 5, dateFetch = 50, lastModifiedAt = 20, version = 3)
                driver.insertChapter(id = 102, mangaId = 20, url = "/chapter/2", read = 1, bookmark = 0, lastPageRead = 2, dateFetch = 70, lastModifiedAt = 30, version = 2)
                driver.execute(
                    null,
                    "INSERT INTO history(id, manga_id, chapter_id, read_at, read_duration) " +
                        "VALUES (200, 10, 100, 1000, 10), (201, 20, 101, 2000, 20), (202, 20, 102, 3000, 30)",
                    0,
                ).await()

                driver.execute(
                    null,
                    "INSERT INTO excluded_scanlator(manga_id, scanlator) VALUES (10, 'Keep'), (20, 'Drop')",
                    0,
                ).await()
                driver.insertTrack(id = 300, mangaId = 10, trackerId = 1, remoteId = 10)
                driver.insertTrack(id = 301, mangaId = 20, trackerId = 1, remoteId = 20)
                driver.insertTrack(id = 302, mangaId = 20, trackerId = 2, remoteId = 30)
                driver.execute(
                    null,
                    "INSERT INTO libraryUpdateError(manga_id, message_id, last_update) VALUES (20, 7, 123)",
                    0,
                ).await()

                // An ordinary manga that merges the two copies as child entries.
                driver.insertManga(
                    id = 60,
                    sourceId = 100L,
                    url = "/merge/60",
                    favoriteAt = null,
                    favoriteModifiedAt = null,
                    notes = "",
                    readerFlags = 0,
                    chapterFlags = 0,
                    coverLastModified = 0,
                    lastModifiedAt = 0,
                    version = 0,
                    remoteCover = null,
                )
                driver.execute(
                    null,
                    "INSERT INTO merge(manga_id, chapter_sort_mode, info_manga_id) VALUES (60, 1, NULL)",
                    0,
                ).await()
                driver.execute(
                    null,
                    "INSERT INTO merged_entry(merge_id, manga_id, fetch_chapter_updates, download_chapters, chapter_priority) " +
                        "VALUES (60, 10, 1, 1, 0), (60, 20, 1, 0, 4)",
                    0,
                ).await()

                driver.execute(
                    null,
                    "CREATE TRIGGER insert_last_favorited_at_mangas AFTER INSERT ON manga " +
                        "WHEN new.user_favorite_at IS NOT NULL AND new.favorite_modified_at IS NULL " +
                        "BEGIN UPDATE manga SET favorite_modified_at = strftime('%s', 'now') WHERE id = new.id; END",
                    0,
                ).await()

                Database.Schema.migrate(driver, 72L, Database.Schema.version).await()

                // The duplicate row is gone, the favourite survived, and every user field that
                // only the duplicate carried moved onto it.
                driver.scalarLong("SELECT count(*) FROM manga WHERE source_id = $HITOMI_ID") shouldBe 4L
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 10") shouldBe canonical(1001)
                driver.scalarLong("SELECT user_favorite_at FROM manga WHERE id = 10") shouldBe 1000L
                driver.scalarLong("SELECT favorite_modified_at FROM manga WHERE id = 10") shouldBe 500L
                driver.scalarString("SELECT user_notes FROM manga WHERE id = 10") shouldBe "old note"
                driver.scalarLong("SELECT user_reader_flags FROM manga WHERE id = 10") shouldBe 4L
                driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 10") shouldBe 8L
                driver.scalarLong("SELECT state_cover_last_modified FROM manga WHERE id = 10") shouldBe 200L
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 10") shouldBe 200L
                driver.scalarLong("SELECT version FROM manga WHERE id = 10") shouldBe 5L
                driver.scalarString("SELECT user_title FROM manga WHERE id = 10") shouldBe "Edited"
                driver.scalarString("SELECT remote_cover FROM manga WHERE id = 10") shouldBe "https://keeper/cover"
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 20") shouldBe 0L

                // The other forms became canonical, and malformed/non-Hitomi rows stayed untouched.
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 30") shouldBe canonical(1002)
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 40") shouldBe "/manga/not-a-number.html"
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 50") shouldBe "/manga/some-slug-1001.html"

                // A slug with dots still resolves to its gallery id; the surviving favourite
                // keeps the duplicate's favorite_modified_at rather than a freshly stamped one.
                driver.scalarString("SELECT remote_url FROM manga WHERE id = 70") shouldBe canonical(1003)
                driver.scalarLong("SELECT favorite_modified_at FROM manga WHERE id = 70") shouldBe 650L
                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 80") shouldBe 0L

                // A colliding chapter kept one row, merged its user flags and carried its history;
                // the non-colliding chapter moved onto the surviving manga.
                driver.scalarLong("SELECT count(*) FROM chapter WHERE manga_id = 10") shouldBe 2L
                driver.scalarLong("SELECT user_read FROM chapter WHERE id = 100") shouldBe 1L
                driver.scalarLong("SELECT user_bookmark FROM chapter WHERE id = 100") shouldBe 1L
                driver.scalarLong("SELECT user_last_page_read FROM chapter WHERE id = 100") shouldBe 5L
                driver.scalarLong("SELECT state_date_fetch FROM chapter WHERE id = 100") shouldBe 50L
                driver.scalarLong("SELECT version FROM chapter WHERE id = 100") shouldBe 3L
                driver.scalarLong("SELECT count(*) FROM chapter WHERE id = 102 AND manga_id = 10") shouldBe 1L

                driver.scalarLong("SELECT count(*) FROM history") shouldBe 2L
                driver.scalarLong("SELECT chapter_id FROM history WHERE id = 200") shouldBe 100L
                driver.scalarLong("SELECT read_at FROM history WHERE id = 200") shouldBe 2000L
                driver.scalarLong("SELECT read_duration FROM history WHERE id = 200") shouldBe 30L
                driver.scalarLong("SELECT manga_id FROM history WHERE id = 202") shouldBe 10L
                driver.scalarLong("SELECT read_at FROM history WHERE id = 202") shouldBe 3000L

                driver.scalarLong("SELECT count(*) FROM excluded_scanlator WHERE manga_id = 10") shouldBe 2L
                driver.scalarLong("SELECT count(*) FROM excluded_scanlator WHERE manga_id = 20") shouldBe 0L
                driver.scalarLong("SELECT count(*) FROM manga_category WHERE manga_id = 10") shouldBe 2L
                driver.scalarLong(
                    "SELECT count(*) FROM manga_category WHERE manga_id = 10 AND category_id IN (1, 2)",
                ) shouldBe 2L
                driver.scalarLong("SELECT count(*) FROM manga_category WHERE manga_id = 20") shouldBe 0L
                driver.scalarLong("SELECT count(*) FROM manga_track WHERE manga_id = 10") shouldBe 2L
                driver.scalarLong(
                    "SELECT count(*) FROM manga_track WHERE manga_id = 10 AND tracker_id IN (1, 2)",
                ) shouldBe 2L
                driver.scalarLong("SELECT count(*) FROM manga_track WHERE manga_id = 20") shouldBe 0L
                driver.scalarLong("SELECT remote_id FROM manga_track WHERE manga_id = 10 AND tracker_id = 1") shouldBe 10L
                driver.scalarLong("SELECT count(*) FROM libraryUpdateError WHERE manga_id = 10") shouldBe 1L
                driver.scalarLong("SELECT manga_id FROM libraryUpdateError") shouldBe 10L

                // The merge's duplicate child entry collapsed onto the survivor, keeping its row.
                driver.scalarLong("SELECT count(*) FROM merged_entry WHERE merge_id = 60") shouldBe 1L
                driver.scalarLong("SELECT manga_id FROM merged_entry WHERE merge_id = 60") shouldBe 10L
                driver.scalarLong("SELECT chapter_priority FROM merged_entry WHERE merge_id = 60") shouldBe 0L

                // No scratch table or dangling reference is left behind, and the dropped sync
                // triggers are back with their .sq definitions.
                driver.scalarLong(
                    "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name LIKE 'kun_hitomi_%'",
                ) shouldBe 0L
                driver.scalarLong(
                    "SELECT count(*) FROM sqlite_master WHERE type = 'trigger' AND name IN (" +
                        "'update_last_modified_at_mangas', 'update_last_favorited_at_mangas', " +
                        "'update_manga_version', 'update_last_modified_at_chapters', " +
                        "'update_chapter_and_manga_version', 'insert_manga_category_update_version', " +
                        "'delete_manga_category_update_version', 'insert_manga_track_update_version', " +
                        "'update_manga_track_update_version', 'delete_manga_track_update_version')",
                ) shouldBe 10L
                driver.foreignKeyViolations() shouldBe 0L

                // New user edits still stamp/version through the recreated triggers.
                val lastModifiedBefore = driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 10")
                lastModifiedBefore shouldBe 200L
                driver.execute(null, "UPDATE manga SET remote_description = 'changed' WHERE id = 10", 0).await()
                val lastModifiedAfter = driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 10") ?: 0
                (lastModifiedAfter > lastModifiedBefore!!) shouldBe true
                (driver.scalarLong("SELECT version FROM manga WHERE id = 10") ?: 0) shouldBe 6L
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `duplicate hitomi rows carry remote metadata, merge settings and queued history tombstones`() {
        runBlocking {
            val dbFile = Files.createTempFile("komikku-hitomi-metadata-migration-test", ".db")
            Files.copy(Path.of("src/main/sqldelight/49.db"), dbFile, REPLACE_EXISTING)
            val driver = JdbcSqliteDriver("jdbc:sqlite:$dbFile")
            try {
                // Stop at 75 (the schema before 75.sqm) so the rows can carry the tachiyomix 1.7
                // metadata columns added by 72.sqm.
                Database.Schema.migrate(driver, 49L, 75L).await()
                driver.dropSyncTriggers()

                driver.insertNewSchemaManga(
                    id = 10,
                    sourceId = HITOMI_ID,
                    url = canonical(2001),
                    favoriteAt = 1000,
                    favoriteModifiedAt = 500,
                    remoteTitle = "Keep title",
                    remoteAuthor = "",
                    remoteArtist = "",
                    remoteDescription = "",
                    remoteGenre = "[]",
                    remoteMemo = "{}",
                    remoteAltTitles = """["Keep alt"]""",
                    remoteBanner = null,
                    remoteLanguage = "en",
                    remoteOriginalLanguage = "keep-original",
                    remoteExternalLinks = "[]",
                    remoteExtraInfo = "[]",
                    remoteTrackers = "{}",
                    remoteStats = """{"keep":1}""",
                    remoteCover = "https://keeper/cover",
                    lastModifiedAt = 100,
                    version = 2,
                )
                driver.insertNewSchemaManga(
                    id = 20,
                    sourceId = HITOMI_ID,
                    url = "/manga/some-slug-2001.html",
                    favoriteAt = null,
                    favoriteModifiedAt = 300,
                    remoteTitle = "Duplicate title",
                    remoteAuthor = "Drop author",
                    remoteArtist = "Drop artist",
                    remoteDescription = "Duplicate description",
                    remoteGenre = """["Action"]""",
                    remoteMemo = """{"meta":1}""",
                    remoteAltTitles = """["Alt 1"]""",
                    remoteBanner = "https://banner",
                    remoteLanguage = "ja",
                    remoteOriginalLanguage = "drop-original",
                    remoteExternalLinks = """[{"url":"https://e"}]""",
                    remoteExtraInfo = """["x"]""",
                    remoteTrackers = """{"t":"1"}""",
                    remoteStats = """{"views":9}""",
                    remoteCover = "https://drop/cover",
                    lastModifiedAt = 200,
                    version = 5,
                )
                driver.insertNewSchemaManga(
                    id = 30,
                    sourceId = HITOMI_ID,
                    url = canonical(2002),
                    favoriteAt = null,
                    favoriteModifiedAt = null,
                    remoteStats = "{}",
                    lastModifiedAt = 0,
                    version = 0,
                )
                driver.insertNewSchemaManga(
                    id = 50,
                    sourceId = 100L,
                    url = "/other/50",
                    favoriteAt = null,
                    favoriteModifiedAt = null,
                    remoteLanguage = "en",
                    lastModifiedAt = 0,
                    version = 0,
                )

                // The duplicate's merge settings and its child entry follow the survivor; the
                // survivor already has a merge row, so info and copy-read-state fall back to the
                // duplicate while the survivor's sort mode stays authoritative.
                driver.execute(
                    null,
                    "INSERT INTO merge(manga_id, chapter_sort_mode, info_manga_id, copy_read_state) " +
                        "VALUES (10, 1, NULL, 0), (20, 2, 30, 1)",
                    0,
                ).await()
                driver.execute(
                    null,
                    "INSERT INTO merged_entry(merge_id, manga_id, fetch_chapter_updates, download_chapters, chapter_priority) " +
                        "VALUES (20, 50, 1, 0, 5)",
                    0,
                ).await()

                // Chapter metadata on the duplicate fills what the survivor's row lacks, while the
                // survivor's own non-empty fields stay in place.
                driver.insertNewSchemaChapter(
                    id = 100,
                    mangaId = 10,
                    url = "/c/1",
                    name = "Keep name",
                    scanlators = "[]",
                    volume = "",
                    number = "",
                    order = 1,
                    memo = "{}",
                    language = "",
                    note = "",
                    contentAccess = 0,
                    stats = "{}",
                    hasMusic = 0,
                )
                driver.insertNewSchemaChapter(
                    id = 101,
                    mangaId = 20,
                    url = "/c/1",
                    name = "Drop name",
                    scanlators = """["DropTeam"]""",
                    volume = "2",
                    number = "7.5",
                    order = 2,
                    memo = """{"c":1}""",
                    language = "ja",
                    note = "Drop note",
                    contentAccess = 1,
                    stats = """{"p":5}""",
                    hasMusic = 1,
                )

                // Queued history tombstones: two forms of one gallery collapse to one row with the
                // latest removal time, another legacy URL is canonicalised, and a non-Hitomi row is
                // left untouched.
                driver.execute(
                    null,
                    "INSERT INTO pending_history_deletion(source_id, manga_url, chapter_url, removed_at_ms) VALUES " +
                        "($HITOMI_ID, '${canonical(2001)}', '/c/1', 100), " +
                        "($HITOMI_ID, '/manga/some-slug-2001.html', '/c/1', 300), " +
                        "($HITOMI_ID, 'https://www.hitomi.la/manga/2002.html?x=1#frag', '/c/9', 500), " +
                        "(100, '/manga/some-slug-2001.html', '/c/1', 700)",
                    0,
                ).await()

                Database.Schema.migrate(driver, 75L, Database.Schema.version).await()

                driver.scalarLong("SELECT count(*) FROM manga WHERE id = 20") shouldBe 0L
                driver.scalarString("SELECT remote_title FROM manga WHERE id = 10") shouldBe "Keep title"
                driver.scalarString("SELECT remote_description FROM manga WHERE id = 10") shouldBe "Duplicate description"
                driver.scalarString("SELECT remote_author FROM manga WHERE id = 10") shouldBe "Drop author"
                driver.scalarString("SELECT remote_artist FROM manga WHERE id = 10") shouldBe "Drop artist"
                driver.scalarString("SELECT remote_genre FROM manga WHERE id = 10") shouldBe """["Action"]"""
                driver.scalarString("SELECT CAST(remote_memo AS TEXT) FROM manga WHERE id = 10") shouldBe """{"meta":1}"""
                driver.scalarString("SELECT remote_alt_titles FROM manga WHERE id = 10") shouldBe """["Keep alt"]"""
                driver.scalarString("SELECT remote_banner FROM manga WHERE id = 10") shouldBe "https://banner"
                driver.scalarString("SELECT remote_language FROM manga WHERE id = 10") shouldBe "en"
                driver.scalarString("SELECT remote_original_language FROM manga WHERE id = 10") shouldBe "keep-original"
                driver.scalarString("SELECT remote_external_links FROM manga WHERE id = 10") shouldBe """[{"url":"https://e"}]"""
                driver.scalarString("SELECT remote_extra_info FROM manga WHERE id = 10") shouldBe """["x"]"""
                driver.scalarString("SELECT remote_trackers FROM manga WHERE id = 10") shouldBe """{"t":"1"}"""
                driver.scalarString("SELECT remote_stats FROM manga WHERE id = 10") shouldBe """{"keep":1}"""
                driver.scalarString("SELECT remote_cover FROM manga WHERE id = 10") shouldBe "https://keeper/cover"

                driver.scalarLong("SELECT chapter_sort_mode FROM merge WHERE manga_id = 10") shouldBe 1L
                driver.scalarLong("SELECT info_manga_id FROM merge WHERE manga_id = 10") shouldBe 30L
                driver.scalarLong("SELECT copy_read_state FROM merge WHERE manga_id = 10") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM merge WHERE manga_id = 20") shouldBe 0L
                driver.scalarLong("SELECT manga_id FROM merged_entry WHERE merge_id = 10") shouldBe 50L
                driver.scalarLong("SELECT chapter_priority FROM merged_entry WHERE merge_id = 10") shouldBe 5L

                driver.scalarLong("SELECT count(*) FROM chapter WHERE id = 101") shouldBe 0L
                driver.scalarString("SELECT remote_name FROM chapter WHERE id = 100") shouldBe "Keep name"
                driver.scalarString("SELECT remote_scanlators FROM chapter WHERE id = 100") shouldBe """["DropTeam"]"""
                driver.scalarString("SELECT remote_volume FROM chapter WHERE id = 100") shouldBe "2"
                driver.scalarString("SELECT remote_number FROM chapter WHERE id = 100") shouldBe "7.5"
                driver.scalarString("SELECT remote_language FROM chapter WHERE id = 100") shouldBe "ja"
                driver.scalarString("SELECT remote_note FROM chapter WHERE id = 100") shouldBe "Drop note"
                driver.scalarLong("SELECT remote_order FROM chapter WHERE id = 100") shouldBe 1L
                driver.scalarString("SELECT CAST(remote_memo AS TEXT) FROM chapter WHERE id = 100") shouldBe """{"c":1}"""
                driver.scalarLong("SELECT remote_content_access FROM chapter WHERE id = 100") shouldBe 0L
                driver.scalarString("SELECT remote_stats FROM chapter WHERE id = 100") shouldBe """{"p":5}"""
                driver.scalarLong("SELECT remote_has_music FROM chapter WHERE id = 100") shouldBe 1L

                driver.scalarLong("SELECT count(*) FROM pending_history_deletion WHERE source_id = $HITOMI_ID") shouldBe 2L
                driver.scalarLong(
                    "SELECT removed_at_ms FROM pending_history_deletion WHERE source_id = $HITOMI_ID " +
                        "AND manga_url = '${canonical(2001)}' AND chapter_url = '/c/1'",
                ) shouldBe 300L
                driver.scalarLong(
                    "SELECT removed_at_ms FROM pending_history_deletion WHERE source_id = $HITOMI_ID " +
                        "AND manga_url = '${canonical(2002)}' AND chapter_url = '/c/9'",
                ) shouldBe 500L
                driver.scalarLong(
                    "SELECT count(*) FROM pending_history_deletion WHERE source_id = 100 " +
                        "AND manga_url = '/manga/some-slug-2001.html' AND removed_at_ms = 700",
                ) shouldBe 1L
                driver.scalarLong(
                    "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name LIKE 'kun_hitomi_%'",
                ) shouldBe 0L
                driver.foreignKeyViolations() shouldBe 0L
            } finally {
                driver.close()
            }
        }
    }

    private suspend fun SqlDriver.dropSyncTriggers() {
        val triggers = listOf(
            "update_last_modified_at_mangas",
            "update_last_favorited_at_mangas",
            "update_manga_version",
            "update_last_modified_at_chapters",
            "update_chapter_and_manga_version",
            "insert_manga_category_update_version",
            "delete_manga_category_update_version",
            "insert_manga_track_update_version",
            "update_manga_track_update_version",
            "delete_manga_track_update_version",
        )
        triggers.forEach { execute(null, "DROP TRIGGER IF EXISTS $it", 0).await() }
    }

    private suspend fun SqlDriver.insertNewSchemaManga(
        id: Long,
        sourceId: Long,
        url: String,
        favoriteAt: Long?,
        favoriteModifiedAt: Long?,
        remoteTitle: String = "Title",
        remoteAuthor: String? = null,
        remoteArtist: String? = null,
        remoteDescription: String? = null,
        remoteGenre: String? = null,
        remoteMemo: String = "{}",
        remoteAltTitles: String = "[]",
        remoteBanner: String? = null,
        remoteLanguage: String? = null,
        remoteOriginalLanguage: String? = null,
        remoteExternalLinks: String = "[]",
        remoteExtraInfo: String = "[]",
        remoteTrackers: String = "{}",
        remoteStats: String = "{}",
        remoteCover: String? = null,
        lastModifiedAt: Long = 0,
        version: Long = 0,
    ) {
        execute(
            null,
            """
            INSERT INTO manga(
                id, source_id, remote_url, remote_title, remote_author, remote_artist,
                remote_description, remote_genre, remote_status,
                remote_cover, remote_update_strategy, remote_memo, remote_alt_titles, remote_banner,
                remote_language, remote_original_language, remote_external_links, remote_extra_info,
                remote_trackers, remote_stats, user_favorite_at, user_notes, user_reader_flags,
                user_chapter_flags, state_chapter_fetch_interval, state_initialized,
                state_cover_last_modified, last_modified_at, version, is_syncing, favorite_modified_at
            ) VALUES (
                $id, $sourceId, ${url.quote()}, ${remoteTitle.quote()}, ${remoteAuthor.sql()},
                ${remoteArtist.sql()}, ${remoteDescription.sql()}, ${remoteGenre.sql()}, 0,
                ${remoteCover.sql()}, 0, CAST(${remoteMemo.quote()} AS BLOB), ${remoteAltTitles.quote()},
                ${remoteBanner.sql()}, ${remoteLanguage.sql()}, ${remoteOriginalLanguage.sql()},
                ${remoteExternalLinks.quote()}, ${remoteExtraInfo.quote()}, ${remoteTrackers.quote()},
                ${remoteStats.quote()}, ${favoriteAt ?: "NULL"}, '', 0, 0, 0, 1, 0,
                $lastModifiedAt, $version, 0, ${favoriteModifiedAt ?: "NULL"}
            )
            """.trimIndent(),
            0,
        ).await()
    }

    private suspend fun SqlDriver.insertNewSchemaChapter(
        id: Long,
        mangaId: Long,
        url: String,
        name: String = "Chapter",
        scanlators: String = "[]",
        volume: String = "",
        number: String = "1",
        order: Long = 1,
        memo: String = "{}",
        language: String = "",
        note: String = "",
        contentAccess: Long = 0,
        stats: String = "{}",
        hasMusic: Long = 0,
    ) {
        execute(
            null,
            """
            INSERT INTO chapter(
                id, manga_id, remote_url, remote_name, remote_scanlators, remote_volume,
                remote_number, remote_order, remote_memo, remote_language, remote_note,
                remote_content_access, remote_stats, remote_has_music,
                user_read, user_bookmark, user_last_page_read, state_date_fetch,
                last_modified_at, version, is_syncing
            ) VALUES (
                $id, $mangaId, ${url.quote()}, ${name.quote()}, ${scanlators.quote()},
                ${volume.quote()}, ${number.quote()},
                $order, CAST(${memo.quote()} AS BLOB), ${language.quote()}, ${note.quote()},
                $contentAccess, ${stats.quote()}, $hasMusic,
                0, 0, 0, 100, 10, 1, 0
            )
            """.trimIndent(),
            0,
        ).await()
    }

    private fun String.quote(): String = "'" + replace("'", "''") + "'"

    private fun String?.sql(): String = this?.quote() ?: "NULL"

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
    ) {
        execute(
            null,
            """
            INSERT INTO manga(
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
                remote_memo, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized, remote_cover,
                state_cover_last_modified, last_modified_at, version, is_syncing,
                user_favorite_at, favorite_modified_at, user_title
            ) VALUES (
                $id, $sourceId, '${url.replace("'", "''")}', 'Title', 0, 0,
                CAST('{}' AS BLOB), '${notes.replace("'", "''")}', $readerFlags, $chapterFlags,
                0, 1, ${remoteCover?.let { "'${it.replace("'", "''")}'" } ?: "NULL"},
                $coverLastModified, $lastModifiedAt, $version, 0,
                ${favoriteAt ?: "NULL"}, ${favoriteModifiedAt ?: "NULL"},
                ${userTitle?.let { "'${it.replace("'", "''")}'" } ?: "NULL"}
            )
            """.trimIndent(),
            0,
        ).await()
    }

    private suspend fun SqlDriver.insertChapter(
        id: Long,
        mangaId: Long,
        url: String,
        read: Int,
        bookmark: Int,
        lastPageRead: Int,
        dateFetch: Long,
        lastModifiedAt: Long,
        version: Long,
    ) {
        execute(
            null,
            "INSERT INTO chapter(id, manga_id, remote_url, remote_name, remote_chapter_number, remote_order, remote_memo, user_read, user_bookmark, user_last_page_read, state_date_fetch, last_modified_at, version, is_syncing) " +
                "VALUES ($id, $mangaId, '${url.replace("'", "''")}', 'Chapter', 1.0, 1, CAST('{}' AS BLOB), $read, $bookmark, $lastPageRead, $dateFetch, $lastModifiedAt, $version, 0)",
            0,
        ).await()
    }

    private suspend fun SqlDriver.insertTrack(id: Long, mangaId: Long, trackerId: Long, remoteId: Long) {
        execute(
            null,
            "INSERT INTO manga_track(id, manga_id, tracker_id, remote_id, remote_url, library_id, title, last_chapter_read, total_chapters, status, score, start_date, finish_date, private) " +
                "VALUES ($id, $mangaId, $trackerId, $remoteId, 'https://tracker/$remoteId', NULL, 'Title', 1.0, 10, 0, 0.0, NULL, NULL, 0)",
            0,
        ).await()
    }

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

    private companion object {
        const val HITOMI_ID = 690123758188633713L
    }
}
// KUN <--
