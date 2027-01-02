// KUN -->
package komikun.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.updates.UpdatesRepositoryImpl
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Instant

/**
 * Excluded-scanlator semantics are exercised through the real views and queries: the CASE fast path
 * must be logically identical to the former `json_each` join, including `[]` -> `[""]` and the empty
 * scanlator string, and every query must skip JSON parsing for a manga that excludes nothing.
 */
class ExcludedScanlatorQueryTest {

    @Test
    fun `library counts and lastRead honour included mixed and empty-array scanlators`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.seed()
            val library = MangaRepositoryImpl(database).getLibraryManga().associateBy { it.id }

            library.keys shouldBe setOf(1L, 2L, 3L, 900L, 9L, 10L)

            // Manga 1: 101 all excluded, 102/103/104 included.
            library.getValue(1L).run {
                totalChapters shouldBe 3L
                readCount shouldBe 1L
                bookmarkCount shouldBe 1L
                bookmarkReadCount shouldBe 1L
                // Chapter 101 has the latest history row but is excluded; 103 (4000) is the max left.
                lastRead shouldBe Instant.fromEpochMilliseconds(4000)
                categories shouldBe listOf(1L)
            }
            // Manga 2 excludes the empty scanlator, so the empty-array chapter 201 is dropped.
            library.getValue(2L).run {
                totalChapters shouldBe 1L
                readCount shouldBe 1L
                lastRead shouldBe Instant.fromEpochMilliseconds(3500)
                categories shouldBe listOf(0L)
            }
            // Manga 3 has no exclusions: the otherwise-excluded name still counts.
            library.getValue(3L).run {
                totalChapters shouldBe 2L
                readCount shouldBe 0L
                lastRead shouldBe Instant.fromEpochMilliseconds(2500)
                categories shouldBe listOf(1L, 2L)
            }
            // Merge parent counts deduped child chapters except the all-excluded child chapter.
            library.getValue(900L).run {
                totalChapters shouldBe 2L
                readCount shouldBe 1L
            }
        } finally {
            driver.close()
        }
    }

    @Test
    fun `nonLibrary view mirrors library counts and read filter`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.seed()
            val readNonLibrary = MangaRepositoryImpl(database).getReadMangaNotInLibraryView().associateBy { it.id }

            // Manga 4 and the non-library merged child manga 6 have a read chapter; manga 5 and
            // child 7 have none.
            readNonLibrary.keys shouldBe setOf(4L, 6L)
            readNonLibrary.getValue(4L).run {
                totalChapters shouldBe 1L
                readCount shouldBe 1L
                lastRead shouldBe Instant.fromEpochMilliseconds(1200)
            }
            readNonLibrary.getValue(6L).run {
                totalChapters shouldBe 1L
                readCount shouldBe 1L
            }
            // Manga 5 and child 7 are in the nonLibrary view, just filtered by readCount != 0.
            database.libraryViewQueries.readMangaNonLibrary().awaitAsList()
                .associate { it.id to (it.totalCount to it.readCount) }
                .keys shouldBe setOf(4L, 6L)
        } finally {
            driver.close()
        }
    }

    @Test
    fun `history aggregates exclude listed chapters and keeps latest row per manga`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.seed()
            val history = HistoryRepositoryImpl(database)
            val rows = history.getHistory(
                query = "",
                unfinishedManga = null,
                unfinishedChapter = null,
                nonLibraryEntries = null,
                includedCategories = emptyList(),
                excludedCategories = emptyList(),
                inclusionWins = false,
            ).first()

            rows.map { it.mangaId } shouldContainExactly listOf(2L, 1L, 3L, 6L, 4L)

            // Manga 1 returns its latest row (101 at 5000) even though that chapter is excluded from
            // the aggregate counts; counts still drop chapter 101.
            val manga1 = rows.single { it.mangaId == 1L }
            manga1.chapterId shouldBe 101L
            manga1.totalCountCalculated shouldBe 3L
            manga1.readCountCalculated shouldBe 1L
            manga1.readAt shouldBe Instant.fromEpochMilliseconds(5000)

            // Manga 2's empty-array chapter 201 is also excluded from its chapter counts.
            val manga2 = rows.single { it.mangaId == 2L }
            manga2.chapterId shouldBe 201L
            manga2.totalCountCalculated shouldBe 1L
            manga2.readCountCalculated shouldBe 1L

            // The zero read date is not listed.
            rows.none { it.mangaId == 5L } shouldBe true

            // Search, category and non-library filters still work on the collapsed rows.
            history.getHistory(
                query = "alpha",
                unfinishedManga = null,
                unfinishedChapter = null,
                nonLibraryEntries = null,
                includedCategories = emptyList(),
                excludedCategories = emptyList(),
                inclusionWins = false,
            ).first().map { it.mangaId } shouldContainExactly listOf(1L)
            history.getHistory(
                query = "",
                unfinishedManga = null,
                unfinishedChapter = null,
                nonLibraryEntries = null,
                includedCategories = listOf(1L),
                excludedCategories = emptyList(),
                inclusionWins = false,
            ).first().map { it.mangaId } shouldContainExactlyInAnyOrder listOf(1L, 3L)
            history.getHistory(
                query = "",
                unfinishedManga = null,
                unfinishedChapter = null,
                nonLibraryEntries = null,
                includedCategories = emptyList(),
                excludedCategories = listOf(2L),
                inclusionWins = false,
            ).first().map { it.mangaId } shouldContainExactlyInAnyOrder listOf(1L, 2L, 4L, 6L)
            history.getHistory(
                query = "",
                unfinishedManga = null,
                unfinishedChapter = null,
                nonLibraryEntries = true,
                includedCategories = emptyList(),
                excludedCategories = emptyList(),
                inclusionWins = false,
            ).first().map { it.mangaId } shouldContainExactly listOf(6L, 4L)
        } finally {
            driver.close()
        }
    }

    @Test
    fun `history unfinishedChapter filters before choosing each manga latest row`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.seed()
            val history = HistoryRepositoryImpl(database)

            // Keep unread chapters (read != true): manga 1's latest unread row is chapter 101 (5000),
            // not its latest row overall if chapter 103 were picked first.
            history.getHistory(
                query = "",
                unfinishedManga = null,
                unfinishedChapter = true,
                nonLibraryEntries = null,
                includedCategories = emptyList(),
                excludedCategories = emptyList(),
                inclusionWins = false,
            ).first().single { it.mangaId == 1L }.chapterId shouldBe 101L

            // Keep read chapters (read != false): only chapter 102 (3000) remains, even though it is
            // older than chapters 101/103.
            history.getHistory(
                query = "",
                unfinishedManga = null,
                unfinishedChapter = false,
                nonLibraryEntries = null,
                includedCategories = emptyList(),
                excludedCategories = emptyList(),
                inclusionWins = false,
            ).first().single { it.mangaId == 1L }.chapterId shouldBe 102L

            // Manga 2's only read-positive chapter is excluded from totals, but both unfinished row
            // picks still follow the chapter's own read state.
            history.getHistory(
                query = "",
                unfinishedManga = null,
                unfinishedChapter = false,
                nonLibraryEntries = null,
                includedCategories = emptyList(),
                excludedCategories = emptyList(),
                inclusionWins = false,
            ).first().single { it.mangaId == 2L }.chapterId shouldBe 202L
        } finally {
            driver.close()
        }
    }

    @Test
    fun `updates view computes excludedScanlator and filters preserve semantics`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.seed()
            val rows = database.updatesViewQueries.getRecentUpdatesWithFilters(
                after = Instant.fromEpochMilliseconds(1000),
                read = null,
                started = null,
                bookmarked = null,
                includedEmpty = true,
                includedCategories = emptyList(),
                excludedEmpty = true,
                excludedCategories = emptyList(),
                hideExcludedScanlators = 0,
                limit = 100,
            ).awaitAsList()

            // Chapter 302 has dateUpload 500 and is outside the after window.
            rows.none { it.chapterId == 302L } shouldBe true
            val excludedByChapter = rows.associate { it.chapterId to it.excludedScanlator }
            // All scanlators excluded -> the excluded name (including "" for the empty-array case).
            excludedByChapter.getValue(101L) shouldBe "GroupA"
            excludedByChapter.getValue(201L) shouldBe ""
            // One remaining scanlator: mixed list and non-excluded names are NOT excluded.
            excludedByChapter.getValue(103L) shouldBe null
            excludedByChapter.getValue(102L) shouldBe null
            excludedByChapter.getValue(104L) shouldBe null
            excludedByChapter.getValue(202L) shouldBe null
            // Merged child chapter 601 is all-excluded; 602/701 remain.
            excludedByChapter.getValue(601L) shouldBe "Bad"
            excludedByChapter.getValue(602L) shouldBe null
            excludedByChapter.getValue(701L) shouldBe null

            // hideExcludedScanlators drops exactly the all-excluded rows.
            val visible = database.updatesViewQueries.getRecentUpdatesWithFilters(
                after = Instant.fromEpochMilliseconds(1000),
                read = null,
                started = null,
                bookmarked = null,
                includedEmpty = true,
                includedCategories = emptyList(),
                excludedEmpty = true,
                excludedCategories = emptyList(),
                hideExcludedScanlators = 1,
                limit = 100,
            ).awaitAsList().map { it.chapterId }
            visible.none { it in setOf(101L, 201L, 601L) } shouldBe true
            visible.containsAll(listOf(102L, 103L, 104L, 202L, 602L, 701L)) shouldBe true

            // Read/started/bookmarked filters.
            fun visibleWith(
                read: Boolean? = null,
                started: Long? = null,
                bookmarked: Boolean? = null,
                included: List<Long> = emptyList(),
                excluded: List<Long> = emptyList(),
                limit: Long = 100,
            ) = runBlocking {
                database.updatesViewQueries.getRecentUpdatesWithFilters(
                    after = Instant.fromEpochMilliseconds(1000),
                    read = read,
                    started = started,
                    bookmarked = bookmarked,
                    includedEmpty = included.isEmpty(),
                    includedCategories = included,
                    excludedEmpty = excluded.isEmpty(),
                    excludedCategories = excluded,
                    hideExcludedScanlators = 0,
                    limit = limit,
                ).awaitAsList().map { it.chapterId }
            }
            visibleWith(read = true).containsAll(listOf(102L, 202L, 602L)) shouldBe true
            visibleWith(read = true).none { it in listOf(101L, 103L, 104L) } shouldBe true
            visibleWith(started = 1) shouldContainExactly listOf(103L)
            visibleWith(bookmarked = true) shouldContainExactly listOf(102L)
            visibleWith(included = listOf(1L)) shouldContainExactlyInAnyOrder listOf(101L, 102L, 103L, 104L, 301L)
            visibleWith(excluded = listOf(1L), limit = 100).none { it in listOf(101L, 102L, 103L, 104L) } shouldBe true
            visibleWith(limit = 2).size shouldBe 2
            // Ordering is by dateFetch descending.
            rows.zipWithNext().all { (first, second) -> first.dateFetch >= second.dateFetch } shouldBe true
        } finally {
            driver.close()
        }
    }

    @Test
    fun `read and unread updates queries keep ordering and limit`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.seed()
            val repository = UpdatesRepositoryImpl(database)
            val after = Instant.fromEpochMilliseconds(1000)

            val read = repository.awaitWithRead(read = true, after = after, limit = 100)
            read.map { it.chapterId } shouldContainExactly listOf(202L, 102L, 602L, 902L)
            val unread = repository.awaitWithRead(read = false, after = after, limit = 2)
            unread.size shouldBe 2
            unread.zipWithNext().all { (first, second) -> first.dateFetch >= second.dateFetch } shouldBe true
        } finally {
            driver.close()
        }
    }

    @Test
    fun `chapter queries exclude listed scanlators and keep bookmark flags`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.seed()
            val chapters = ChapterRepositoryImpl(database)

            chapters.getChapterByMangaId(1L, applyFilter = true).map { it.id }
                .shouldContainExactlyInAnyOrder(listOf(102L, 103L, 104L))
            // Manga 2's empty-array chapter becomes the empty scanlator and is excluded.
            chapters.getChapterByMangaId(2L, applyFilter = true).map { it.id } shouldContainExactly listOf(202L)
            // No exclusions -> every chapter passes.
            chapters.getChapterByMangaId(3L, applyFilter = true).map { it.id }
                .shouldContainExactlyInAnyOrder(listOf(301L, 302L))

            driver.exec("UPDATE manga SET user_chapter_flags = ${Manga.CHAPTER_SHOW_BOOKMARKED} WHERE id = 1")
            chapters.getChapterByMangaId(1L, applyFilter = true).map { it.id } shouldContainExactly listOf(102L)
            driver.exec("UPDATE manga SET user_chapter_flags = ${Manga.CHAPTER_SHOW_NOT_BOOKMARKED} WHERE id = 1")
            chapters.getChapterByMangaId(1L, applyFilter = true).map { it.id }
                .shouldContainExactlyInAnyOrder(listOf(103L, 104L))

            chapters.getDedupedMergedChapters(900L, sortMode = 0, applyFilter = true).map { it.id }
                .shouldContainExactlyInAnyOrder(listOf(602L, 701L))
        } finally {
            driver.close()
        }
    }

    @Test
    fun `malformed scanlator json is not parsed when the manga excludes nothing`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.seedMalformed()
            val library = MangaRepositoryImpl(database).getLibraryManga().associateBy { it.id }
            library.getValue(1L).totalChapters shouldBe 1L
            library.getValue(1L).lastRead shouldBe Instant.fromEpochMilliseconds(3000)
            library.getValue(900L).totalChapters shouldBe 1L

            val history = HistoryRepositoryImpl(database).getHistory(
                query = "",
                unfinishedManga = null,
                unfinishedChapter = null,
                nonLibraryEntries = null,
                includedCategories = emptyList(),
                excludedCategories = emptyList(),
                inclusionWins = false,
            ).first()
            history.single { it.mangaId == 1L }.chapterId shouldBe 101L

            // Bypass the Kotlin JSON column adapter in the mapper: executing the real SQL proves
            // SQLite never calls json_each/json_array_length for these rows.
            database.chapterQueries.getChaptersByMangaId(
                mangaId = 1L,
                applyFilter = 1L,
                bookmarkUnmask = 0L,
                bookmarkMask = 0L,
                mapper = { _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _ -> Unit },
            ).rowCount() shouldBe 1

            database.chapterQueries.getDedupedMergedChapters(
                mangaId = 900L,
                sortMode = 0L,
                applyFilter = 1L,
                bookmarkUnmask = 0L,
                bookmarkMask = 0L,
                mapper = { _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _ -> Unit },
            ).rowCount() shouldBe 1

            database.updatesViewQueries.getUnreadUpdates(
                after = Instant.fromEpochMilliseconds(1000),
                limit = 100,
            ).rowCount() shouldBe 3

            // With an exclusion present the ELSE branch still filters valid JSON correctly.
            driver.exec("INSERT INTO excluded_scanlator(manga_id, scanlator) VALUES (1, 'Bad')")
            driver.exec("UPDATE chapter SET remote_scanlators = '[\"Bad\"]' WHERE id = 101")
            val libraryAfter = MangaRepositoryImpl(database).getLibraryManga().associateBy { it.id }
            libraryAfter.getValue(1L).totalChapters shouldBe 0L
        } finally {
            driver.close()
        }
    }

    private suspend fun <T : Any> app.cash.sqldelight.Query<T>.rowCount(): Int =
        execute { cursor ->
            var count = 0
            while (cursor.next().value) count++
            QueryResult.Value(count)
        }.await()

    private suspend fun newDriver(): SqlDriver =
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { Database.Schema.create(it).await() }

    private suspend fun SqlDriver.seed() {
        exec("BEGIN")
        insertManga(1L, 1L, "Alpha", favoriteAt = 1000L)
        insertManga(2L, 1L, "Beta", favoriteAt = 1000L)
        insertManga(3L, 1L, "Gamma", favoriteAt = 1000L)
        insertManga(4L, 2L, "Delta", favoriteAt = null)
        insertManga(5L, 2L, "Epsilon", favoriteAt = null)
        insertManga(6L, 3L, "Child Six", favoriteAt = null)
        insertManga(7L, 3L, "Child Seven", favoriteAt = null)
        insertManga(900L, 6969L, "Merge", favoriteAt = 1000L)
        insertManga(9L, 1L, "Alpha Two", favoriteAt = 1000L)
        insertManga(10L, 1L, "Different", favoriteAt = 1000L)

        insertChapter(101L, 1L, "GroupA", read = false, dateFetch = 2100)
        insertChapter(102L, 1L, "GroupB", read = true, bookmark = true, lastPageRead = 5, dateFetch = 2200)
        insertChapter(103L, 1L, """["GroupA","GroupB"]""", rawScanlators = true, read = false, lastPageRead = 3, dateFetch = 2300)
        insertChapter(104L, 1L, "[]", rawScanlators = true, read = false, dateFetch = 2400)
        insertChapter(201L, 2L, "[]", rawScanlators = true, read = false, dateFetch = 2050)
        insertChapter(202L, 2L, "GroupB", read = true, dateFetch = 2250)
        insertChapter(301L, 3L, "GroupA", read = false, dateFetch = 2150)
        insertChapter(302L, 3L, "[]", rawScanlators = true, read = false, dateFetch = 2050, dateUpload = 500)
        insertChapter(401L, 4L, "X", read = true, dateFetch = 2000, dateUpload = 2000)
        insertChapter(501L, 5L, "[]", rawScanlators = true, read = false, dateFetch = 2000)
        insertChapter(601L, 6L, "Bad", read = false, dateFetch = 2050)
        insertChapter(602L, 6L, "Good", read = true, dateFetch = 2150)
        insertChapter(701L, 7L, "Other", read = false, dateFetch = 2100)
        insertChapter(901L, 9L, "Bad", read = false, dateFetch = 2050)
        insertChapter(902L, 9L, "Ok", read = true, dateFetch = 2140)
        insertChapter(1001L, 10L, "Good", read = false, dateFetch = 2000)
        insertChapter(1002L, 10L, "Good2", read = false, dateFetch = 2040)

        exec("INSERT INTO excluded_scanlator(manga_id, scanlator) VALUES (1,'GroupA'),(2,''),(6,'Bad'),(9,'Bad')")
        insertMerge(900L, 6L, 7L)
        insertCategory(1L, "Category 1", 0L)
        insertCategory(2L, "Category 2", 1L)
        insertMangaCategory(1L, 1L)
        insertMangaCategory(3L, 1L)
        insertMangaCategory(3L, 2L)

        insertHistory(1L, 1L, 101L, 5000L)
        insertHistory(2L, 1L, 102L, 3000L)
        insertHistory(3L, 1L, 103L, 4000L)
        insertHistory(4L, 1L, 104L, 2000L)
        insertHistory(5L, 2L, 201L, 6000L)
        insertHistory(6L, 2L, 202L, 3500L)
        insertHistory(7L, 3L, 301L, 2500L)
        insertHistory(8L, 3L, 302L, 1500L)
        insertHistory(9L, 4L, 401L, 1200L)
        insertHistory(10L, 5L, 501L, 0L)
        insertHistory(11L, 6L, 602L, 1800L)

        exec(
            "INSERT INTO manga_track(id, manga_id, tracker_id, remote_id, remote_url, library_id, title, " +
                "last_read_volume, last_read_chapter, total_volumes, total_chapters, status, score) VALUES " +
                "(1, 1, 1, 42, '/track/42', 1, 'Alpha', 0, 1, 0, 3, 0, 0)," +
                "(2, 10, 1, 42, '/track/42', 1, 'Different', 0, 0, 0, 2, 0, 0)",
        )
        exec("COMMIT")
    }

    private suspend fun SqlDriver.seedMalformed() {
        exec("BEGIN")
        insertManga(1L, 1L, "Malformed", favoriteAt = 1000L)
        insertManga(2L, 3L, "Child Malformed", favoriteAt = null)
        insertManga(900L, 6969L, "Merge Parent", favoriteAt = 1000L)
        insertManga(3L, 1L, "Malformed Duplicate", favoriteAt = 1000L)
        insertChapter(101L, 1L, "not-json", rawScanlators = true, read = false, dateFetch = 2000)
        insertChapter(201L, 2L, "not-json", rawScanlators = true, read = false, dateFetch = 2000)
        insertChapter(301L, 3L, "not-json", rawScanlators = true, read = false, dateFetch = 2000)
        exec("INSERT INTO merge(manga_id, chapter_sort_mode, info_manga_id, copy_read_state) VALUES (900, 0, 2, 0)")
        exec("INSERT INTO merged_entry(merge_id, manga_id, fetch_chapter_updates, download_chapters, chapter_priority) VALUES (900, 2, 1, 0, 1)")
        insertHistory(1L, 1L, 101L, 3000L)
        exec("COMMIT")
    }

    private suspend fun SqlDriver.insertManga(id: Long, sourceId: Long, title: String, favoriteAt: Long?) {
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
                $id, $sourceId, '/manga/$id', '${title.replace("'", "''")}', 0, 0,
                '{}', '[]', '[]', '[]', '{}', '{}', $favorite, '', 0, 0, 0, 1, 10, 1, 0,
                ${favoriteAt ?: "NULL"}
            )
            """.trimIndent(),
        )
    }

    private suspend fun SqlDriver.insertChapter(
        id: Long,
        mangaId: Long,
        scanlators: String,
        rawScanlators: Boolean = false,
        read: Boolean,
        bookmark: Boolean = false,
        lastPageRead: Int = 0,
        dateFetch: Long = 2000,
        dateUpload: Long? = 2000,
    ) {
        val json = if (rawScanlators) scanlators else """["${scanlators.replace("\"", "\\\"")}"]"""
        exec(
            """
            INSERT INTO chapter(
                id, manga_id, remote_url, remote_name, remote_scanlators, remote_number,
                remote_order, remote_memo, remote_content_access, remote_stats, remote_has_music,
                user_read, user_bookmark, user_last_page_read, state_date_fetch, remote_date_upload,
                last_modified_at, version, is_syncing
            ) VALUES (
                $id, $mangaId, '/ch/$id', 'Chapter $id', '${json.replace("'", "''")}', '${id % 100}',
                1, '{}', 0, '{}', 0, ${if (read) 1 else 0}, ${if (bookmark) 1 else 0}, $lastPageRead,
                $dateFetch, ${dateUpload ?: "NULL"}, 10, 1, 0
            )
            """.trimIndent(),
        )
    }

    private suspend fun SqlDriver.insertMerge(mergeId: Long, childA: Long, childB: Long) {
        exec("INSERT INTO merge(manga_id, chapter_sort_mode, info_manga_id, copy_read_state) VALUES ($mergeId, 0, $childA, 0)")
        exec(
            "INSERT INTO merged_entry(merge_id, manga_id, fetch_chapter_updates, download_chapters, chapter_priority) VALUES " +
                "($mergeId, $childA, 1, 0, 1), ($mergeId, $childB, 1, 0, 2)",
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
        exec("INSERT INTO history(id, manga_id, chapter_id, read_at, read_duration) VALUES ($historyId, $mangaId, $chapterId, $readAt, 60)")
    }

    private suspend fun SqlDriver.exec(sql: String) {
        execute(null, sql, 0).await()
    }
}
// KUN <--
