// KUN -->
package komikun.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Instant

/**
 * The rewritten latest-row-per-manga `history` query: bookmark mask/unmask flags and the
 * unfinished filters are applied to each manga's calculated counts and latest row selection, and
 * the repository's positional binds must map to the right slots.
 *
 * Fixture highlights:
 * - manga 1 has 5 chapters (bookmark mask shows 2/1, unmask shows 3/2, flags 0 shows 5/3);
 * - manga 2's only unexcluded chapter is read, so it is finished unless the excluded "Bad"
 *   chapter leaks into its counts;
 * - manga 3 becomes finished only under the bookmark mask (its single bookmarked chapter is read);
 * - manga 4 carries multiple history rows and both bookmark flags for combined filter checks;
 * - manga 5 is non-library and ties with manga 6 on `read_at`, while manga 6's two history rows
 *   share a read date, so `ORDER BY read_at DESC, id DESC` and latest-row ties are observable.
 */
class HistoryFilterQueryTest {

    @Test
    fun `bookmark mask and unmask calculate totals and read counts without swapping`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.seed()
            val repository = HistoryRepositoryImpl(database)
            // The view's raw counts feeding the mask/unmask expressions: total, read, bookmark,
            // bookmark-and-read.
            driver.historyViewCounts(1L) shouldBe listOf(5L, 3L, 2L, 1L)
            driver.historyViewCounts(2L) shouldBe listOf(1L, 1L, 0L, 0L)

            // Manga 1: 5 chapters, 2 bookmarked, 3 read, 1 bookmarked-and-read.
            repository.row(driver, database, mangaId = 1L, flags = 0L).run {
                chapterId shouldBe 104L
                totalCountCalculated shouldBe 5L
                readCountCalculated shouldBe 3L
            }
            // Bookmarked-only mask: 2 total, 1 read.
            repository.row(driver, database, mangaId = 1L, flags = Manga.CHAPTER_SHOW_BOOKMARKED).run {
                chapterId shouldBe 104L
                totalCountCalculated shouldBe 2L
                readCountCalculated shouldBe 1L
            }
            // Not-bookmarked unmask: 5 - 2 = 3 total, 3 - 1 = 2 read.
            repository.row(driver, database, mangaId = 1L, flags = Manga.CHAPTER_SHOW_NOT_BOOKMARKED).run {
                chapterId shouldBe 104L
                totalCountCalculated shouldBe 3L
                readCountCalculated shouldBe 2L
            }
            // Back to no bookmark filter.
            repository.row(driver, database, mangaId = 1L, flags = 0L).run {
                totalCountCalculated shouldBe 5L
                readCountCalculated shouldBe 3L
            }

            // Manga 2 has no bookmarked chapters: mask is 0/0, unmask keeps the included 1/1.
            repository.row(driver, database, mangaId = 2L, flags = Manga.CHAPTER_SHOW_BOOKMARKED).run {
                totalCountCalculated shouldBe 0L
                readCountCalculated shouldBe 0L
            }
            repository.row(driver, database, mangaId = 2L, flags = Manga.CHAPTER_SHOW_NOT_BOOKMARKED).run {
                totalCountCalculated shouldBe 1L
                readCountCalculated shouldBe 1L
            }
        } finally {
            driver.close()
        }
    }

    @Test
    fun `unfinishedManga keeps only unfinished or finished calculated counts`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.seed()
            val repository = HistoryRepositoryImpl(database)

            // Excluded-scanlator manga 2 is finished at 1/1; the "Bad" chapter must stay out of
            // its counts or it would look unfinished at 2/1. Every other manga is unfinished
            // because no bookmark flag masks their chapters yet.
            repository.mangaIds(database, unfinishedManga = true) shouldBe listOf(1L, 3L, 4L, 6L, 5L)
            repository.mangaIds(database, unfinishedManga = false) shouldBe listOf(2L)
            repository.row(driver, database, mangaId = 2L).run {
                totalCountCalculated shouldBe 1L
                readCountCalculated shouldBe 1L
            }

            // Manga 3's bookmarked-only count is 1/1 (finished); without the mask it is 3/1.
            driver.updateChapterFlags(3L, Manga.CHAPTER_SHOW_BOOKMARKED)
            repository.mangaIds(database, unfinishedManga = true) shouldBe listOf(1L, 4L, 6L, 5L)
            repository.mangaIds(database, unfinishedManga = false) shouldBe listOf(2L, 3L)
            repository.row(driver, database, mangaId = 3L, flags = Manga.CHAPTER_SHOW_BOOKMARKED).run {
                totalCountCalculated shouldBe 1L
                readCountCalculated shouldBe 1L
            }

            // The not-bookmarked unmask gives 2/0 (unfinished). Swapped mask/unmask binds would
            // report 1/1 here and flip the filter.
            driver.updateChapterFlags(3L, Manga.CHAPTER_SHOW_NOT_BOOKMARKED)
            repository.mangaIds(database, unfinishedManga = true) shouldBe listOf(1L, 3L, 4L, 6L, 5L)
            repository.mangaIds(database, unfinishedManga = false) shouldBe listOf(2L)
            repository.row(driver, database, mangaId = 3L, flags = Manga.CHAPTER_SHOW_NOT_BOOKMARKED).run {
                totalCountCalculated shouldBe 2L
                readCountCalculated shouldBe 0L
            }
        } finally {
            driver.close()
        }
    }

    @Test
    fun `unfinishedChapter selects the latest matching chapter with bookmark counts combined`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.seed()
            val repository = HistoryRepositoryImpl(database)

            // Unread chapters only: manga 3 has no unread history row and drops out; manga 1's
            // latest unread is 104 (9000), not its older 101 read row.
            val unread = repository.rows(database, unfinishedChapter = true)
            unread.map { it.mangaId } shouldBe listOf(1L, 2L, 4L, 6L, 5L)
            unread.map { it.chapterId } shouldBe listOf(104L, 202L, 401L, 602L, 501L)

            // Read chapters only: each manga picks its latest read history row.
            val read = repository.rows(database, unfinishedChapter = false)
            read.map { it.mangaId } shouldBe listOf(1L, 2L, 3L, 4L, 6L)
            read.map { it.chapterId } shouldBe listOf(101L, 201L, 301L, 402L, 601L)

            // Bookmark mask combined with unfinishedChapter: manga 4's counts become 1/0 while
            // chapter selection still picks the latest unread (401) or read (402) row.
            driver.updateChapterFlags(4L, Manga.CHAPTER_SHOW_BOOKMARKED)
            repository.rows(database, unfinishedChapter = true)
                .single { it.mangaId == 4L }
                .run {
                    chapterId shouldBe 401L
                    totalCountCalculated shouldBe 1L
                    readCountCalculated shouldBe 0L
                }
            repository.rows(database, unfinishedChapter = false)
                .single { it.mangaId == 4L }
                .run {
                    chapterId shouldBe 402L
                    totalCountCalculated shouldBe 1L
                    readCountCalculated shouldBe 0L
                }

            // Unmask combined with unfinishedChapter: manga 4's counts become 2/1.
            driver.updateChapterFlags(4L, Manga.CHAPTER_SHOW_NOT_BOOKMARKED)
            repository.rows(database, unfinishedChapter = true)
                .single { it.mangaId == 4L }
                .run {
                    chapterId shouldBe 401L
                    totalCountCalculated shouldBe 2L
                    readCountCalculated shouldBe 1L
                }
            repository.rows(database, unfinishedChapter = false)
                .single { it.mangaId == 4L }
                .run {
                    chapterId shouldBe 402L
                    totalCountCalculated shouldBe 2L
                    readCountCalculated shouldBe 1L
                }
        } finally {
            driver.close()
        }
    }

    @Test
    fun `ordering and latest row ties are deterministic`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.seed()
            val repository = HistoryRepositoryImpl(database)

            val rows = repository.rows(database)
            // One row per manga, newest first; same-date rows break by history id descending.
            rows.map { it.mangaId } shouldBe listOf(1L, 2L, 3L, 4L, 6L, 5L)
            rows.map { it.id } shouldBe listOf(1010L, 2010L, 3010L, 4010L, 6011L, 5010L)
            rows.map { it.chapterId } shouldBe listOf(104L, 202L, 301L, 401L, 602L, 501L)
            rows.map { it.readAt } shouldBe listOf(9000L, 8100L, 8000L, 7000L, 5000L, 5000L)
                .map { Instant.fromEpochMilliseconds(it) }
        } finally {
            driver.close()
        }
    }

    @Test
    fun `search category nonLibrary and unfinished filters compose`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.seed()
            val repository = HistoryRepositoryImpl(database)

            repository.mangaIds(database, query = "alpha") shouldBe listOf(4L)
            repository.mangaIds(database, query = "ALPHA") shouldBe listOf(4L)

            repository.mangaIds(database, includedCategories = listOf(1L)) shouldBe listOf(1L, 3L, 4L)
            repository.mangaIds(database, excludedCategories = listOf(2L)) shouldBe listOf(1L, 4L, 6L)
            repository.mangaIds(
                database,
                includedCategories = listOf(2L),
                excludedCategories = listOf(2L),
            ) shouldBe emptyList()
            repository.mangaIds(
                database,
                includedCategories = listOf(1L),
                excludedCategories = listOf(2L),
                inclusionWins = true,
            ) shouldBe listOf(1L, 3L, 4L)

            repository.mangaIds(database, nonLibraryEntries = true) shouldBe listOf(5L)
            repository.mangaIds(database, nonLibraryEntries = false) shouldBe listOf(1L, 2L, 3L, 4L, 6L)

            val combined = repository.rows(
                database,
                query = "alpha",
                unfinishedManga = true,
                unfinishedChapter = true,
                nonLibraryEntries = false,
                includedCategories = listOf(1L),
                excludedCategories = listOf(2L),
            )
            combined.single().run {
                mangaId shouldBe 4L
                chapterId shouldBe 401L
                totalCountCalculated shouldBe 3L
                readCountCalculated shouldBe 1L
            }
        } finally {
            driver.close()
        }
    }

    private suspend fun HistoryRepositoryImpl.rows(
        database: Database,
        query: String = "",
        unfinishedManga: Boolean? = null,
        unfinishedChapter: Boolean? = null,
        nonLibraryEntries: Boolean? = null,
        includedCategories: List<Long> = emptyList(),
        excludedCategories: List<Long> = emptyList(),
        inclusionWins: Boolean = false,
    ): List<HistoryWithRelations> {
        return getHistory(
            query = query,
            unfinishedManga = unfinishedManga,
            unfinishedChapter = unfinishedChapter,
            nonLibraryEntries = nonLibraryEntries,
            includedCategories = includedCategories,
            excludedCategories = excludedCategories,
            inclusionWins = inclusionWins,
        ).first()
    }

    private suspend fun HistoryRepositoryImpl.row(
        driver: SqlDriver,
        database: Database,
        mangaId: Long,
        flags: Long? = null,
    ): HistoryWithRelations {
        if (flags != null) driver.updateChapterFlags(mangaId, flags)
        return rows(database).single { it.mangaId == mangaId }
    }

    private suspend fun HistoryRepositoryImpl.mangaIds(
        database: Database,
        query: String = "",
        unfinishedManga: Boolean? = null,
        unfinishedChapter: Boolean? = null,
        nonLibraryEntries: Boolean? = null,
        includedCategories: List<Long> = emptyList(),
        excludedCategories: List<Long> = emptyList(),
        inclusionWins: Boolean = false,
    ): List<Long> {
        return rows(
            database = database,
            query = query,
            unfinishedManga = unfinishedManga,
            unfinishedChapter = unfinishedChapter,
            nonLibraryEntries = nonLibraryEntries,
            includedCategories = includedCategories,
            excludedCategories = excludedCategories,
            inclusionWins = inclusionWins,
        ).map { it.mangaId }
    }

    private suspend fun SqlDriver.updateChapterFlags(mangaId: Long, flags: Long) {
        exec("UPDATE manga SET user_chapter_flags = $flags WHERE id = $mangaId")
    }

    private suspend fun SqlDriver.historyViewCounts(mangaId: Long): List<Long> =
        executeQuery(
            null,
            "SELECT totalCount, readCount, bookmarkCount, bookmarkReadCount " +
                "FROM historyView WHERE mangaId = ?",
            { cursor ->
                if (!cursor.next().value) {
                    return@executeQuery QueryResult.Value(emptyList())
                }
                QueryResult.Value(
                    listOf(
                        cursor.getLong(0) ?: 0L,
                        cursor.getLong(1) ?: 0L,
                        cursor.getLong(2) ?: 0L,
                        cursor.getLong(3) ?: 0L,
                    ),
                )
            },
            1,
        ) { bindLong(0, mangaId) }.await()

    private suspend fun newDriver(): SqlDriver =
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { Database.Schema.create(it).await() }

    private suspend fun SqlDriver.seed() {
        exec("BEGIN")
        insertManga(1L, "One Mask", favoriteAt = 1000L)
        insertManga(2L, "Two Excluded", favoriteAt = 1000L)
        insertManga(3L, "Three Bookmark", favoriteAt = 1000L)
        insertManga(4L, "Alpha Combined", favoriteAt = 1000L)
        insertManga(5L, "Five NonLibrary", favoriteAt = null)
        insertManga(6L, "Six Tie", favoriteAt = 1000L)

        // Manga 1: 5 chapters, 2 bookmarked, 3 read, 1 bookmarked and read.
        insertChapter(101L, 1L, read = true, bookmark = true)
        insertChapter(102L, 1L, read = true, bookmark = false)
        insertChapter(103L, 1L, read = true, bookmark = false)
        insertChapter(104L, 1L, read = false, bookmark = true)
        insertChapter(105L, 1L, read = false, bookmark = false)

        // Manga 2: the read chapter stays; the unread "Bad" chapter is excluded from counts.
        insertChapter(201L, 2L, scanlator = "Good", read = true)
        insertChapter(202L, 2L, scanlator = "Bad", read = false)

        // Manga 3: bookmarked-only count is 1/1, without the mask 3/1, unmask 2/0.
        insertChapter(301L, 3L, read = true, bookmark = true)
        insertChapter(302L, 3L, read = false)
        insertChapter(303L, 3L, read = false)

        // Manga 4: multiple history rows for latest-row selection.
        insertChapter(401L, 4L, read = false, bookmark = true)
        insertChapter(402L, 4L, read = true)
        insertChapter(403L, 4L, read = false)

        insertChapter(501L, 5L, read = false)
        insertChapter(502L, 5L, read = true)

        insertChapter(601L, 6L, read = true)
        insertChapter(602L, 6L, read = false)

        exec("INSERT INTO excluded_scanlator(manga_id, scanlator) VALUES (2, 'Bad')")

        insertCategory(1L, "Category 1", 0L)
        insertCategory(2L, "Category 2", 1L)
        insertMangaCategory(1L, 1L)
        insertMangaCategory(2L, 2L)
        insertMangaCategory(3L, 1L)
        insertMangaCategory(3L, 2L)
        insertMangaCategory(4L, 1L)
        insertMangaCategory(5L, 2L)

        insertHistory(1010L, 1L, 104L, 9000L)
        insertHistory(1011L, 1L, 101L, 8500L)
        insertHistory(2010L, 2L, 202L, 8100L)
        insertHistory(2011L, 2L, 201L, 8050L)
        insertHistory(3010L, 3L, 301L, 8000L)
        insertHistory(4010L, 4L, 401L, 7000L)
        insertHistory(4011L, 4L, 402L, 6500L)
        insertHistory(4012L, 4L, 403L, 6400L)
        insertHistory(5010L, 5L, 501L, 5000L)
        insertHistory(6010L, 6L, 601L, 5000L)
        insertHistory(6011L, 6L, 602L, 5000L)
        exec("COMMIT")
    }

    private suspend fun SqlDriver.insertManga(id: Long, title: String, favoriteAt: Long?) {
        val favorite = favoriteAt ?: "NULL"
        exec(
            """
            INSERT INTO manga(
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
                remote_memo, remote_alt_titles, remote_external_links, remote_extra_info,
                remote_trackers, remote_stats, user_favorite_at, user_notes, user_reader_flags,
                user_chapter_flags, state_chapter_fetch_interval, state_initialized,
                last_modified_at, version, is_syncing, favorite_modified_at
            ) VALUES (
                $id, 1, '/manga/$id', '$title', 0, 0,
                '{}', '[]', '[]', '[]', '{}', '{}', $favorite, '', 0, 0, 0, 1, 10, 1, 0,
                ${favoriteAt ?: "NULL"}
            )
            """.trimIndent(),
        )
    }

    private suspend fun SqlDriver.insertChapter(
        id: Long,
        mangaId: Long,
        scanlator: String = "Good",
        read: Boolean,
        bookmark: Boolean = false,
    ) {
        exec(
            """
            INSERT INTO chapter(
                id, manga_id, remote_url, remote_name, remote_scanlators, remote_number,
                remote_order, remote_memo, remote_content_access, remote_stats, remote_has_music,
                user_read, user_bookmark, user_last_page_read, state_date_fetch, remote_date_upload,
                last_modified_at, version, is_syncing
            ) VALUES (
                $id, $mangaId, '/ch/$id', 'Chapter $id', '["$scanlator"]', '${id % 100}',
                1, '{}', 0, '{}', 0, ${if (read) 1 else 0}, ${if (bookmark) 1 else 0}, 0,
                2000, 2000, 10, 1, 0
            )
            """.trimIndent(),
        )
    }

    private suspend fun SqlDriver.insertCategory(id: Long, name: String, order: Long) {
        exec(
            "INSERT INTO category(id, name, `order`, flags, hidden, version, uid, last_modified_at, is_syncing) " +
                "VALUES ($id, '$name', $order, 0, 0, 0, 0, 0, 0)",
        )
    }

    private suspend fun SqlDriver.insertMangaCategory(mangaId: Long, categoryId: Long) {
        exec("INSERT INTO manga_category(manga_id, category_id, last_modified_at) VALUES ($mangaId, $categoryId, 0)")
    }

    private suspend fun SqlDriver.insertHistory(historyId: Long, mangaId: Long, chapterId: Long, readAt: Long) {
        exec(
            "INSERT INTO history(id, manga_id, chapter_id, read_at, read_duration) " +
                "VALUES ($historyId, $mangaId, $chapterId, $readAt, 60)",
        )
    }

    private suspend fun SqlDriver.exec(sql: String) {
        execute(null, sql, 0).await()
    }
}
// KUN <--
