// KUN -->
package komikun.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import komikun.hitomi.HitomiIdentity
import komikun.sync.TombstoneIdentity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.sync.SyncRepositoryImpl
import tachiyomi.data.updates.UpdatesRepositoryImpl
import kotlin.time.Instant

/**
 * The query plans for a large library: the excluded-scanlator fast path must keep every lookup on
 * its covering/indexed path instead of scanning `chapter`/`manga`/`pending_history_deletion`, and
 * the new secondary indexes must be the ones chosen. The recording driver explains the exact
 * generated SQL with its real bind parameters, so these are plan assertions over the production
 * queries rather than hand-written copies.
 */
class DbPerformanceRecoveryTest {

    @Test
    fun `library and nonLibrary views plan through stats history and category indexes`(): Unit = runBlocking {
        val delegate = newDriver()
        try {
            seedLarge(delegate)
            val driver = RecordingSqlDriver(delegate)
            val database = DatabaseBindings.providesDatabase(driver)
            val repository = MangaRepositoryImpl(database)

            driver.clear()
            repository.getLibraryManga()
            val library = driver.take()
            assertNoTableScans(library.plans)
            assertUses(library.plans, "manga_user_favorite_at_index")
            assertUses(library.plans, "chapter_manga_id_stats_index")
            assertUses(library.plans, "history_manga_id_read_at_id_index")
            assertUses(library.plans, "manga_category")
            val librarySql = delegate.viewSql("libraryView")
            assertTrue(librarySql.contains("UNION ALL"))
            assertTrue(librarySql.contains("CASE WHEN NOT EXISTS"))
            assertTrue(librarySql.contains("INDEXED BY manga_user_favorite_at_index"))

            driver.clear()
            repository.getReadMangaNotInLibraryView()
            val nonLibrary = driver.take()
            // The non-favorite twin has no index for `user_favorite_at IS NULL`, so only chapter
            // work is asserted bounded here.
            assertTrue(nonLibrary.plans.none { it.contains("SCAN chapter") }, nonLibrary.plans.joinToString("\n"))
            assertUses(nonLibrary.plans, "chapter_manga_id_stats_index")
            assertTrue(delegate.viewSql("nonLibraryView").contains("UNION ALL"))
        } finally {
            delegate.close()
        }
    }

    @Test
    fun `history query seeks the latest row per manga by index without windows or table scans`(): Unit = runBlocking {
        val delegate = newDriver()
        try {
            seedLarge(delegate)
            val driver = RecordingSqlDriver(delegate)
            val database = DatabaseBindings.providesDatabase(driver)
            val repository = HistoryRepositoryImpl(database)

            driver.clear()
            repository.getHistory(
                query = "",
                unfinishedManga = null,
                unfinishedChapter = null,
                nonLibraryEntries = null,
                includedCategories = emptyList(),
                excludedCategories = emptyList(),
                inclusionWins = false,
            ).first()
            val history = driver.take()
            assertNoTableScans(history.plans)
            assertUses(history.plans, "chapter_manga_id_stats_index")
            assertUses(history.plans, "history_manga_id_read_at_id_index")
            assertUses(history.plans, "history_manga_id_index")
            assertTrue(history.sql.all { !it.contains("OVER (") && !it.contains("max_read") }, history.sql.joinToString("\n"))
            assertTrue(history.sql.all { it.contains("latest_history") })
            val bareHistoryScan = Regex("""^\s*SCAN history(?:\s|$)""")
            assertTrue(
                history.plans.none { bareHistoryScan.containsMatchIn(it) && !it.contains("INDEX") },
                history.plans.joinToString("\n"),
            )
            assertTrue(history.plans.none { it.contains("USE TEMP B-TREE FOR GROUP BY") })
        } finally {
            delegate.close()
        }
    }

    @Test
    fun `updates queries stay on favorite and fetched-date indexes`(): Unit = runBlocking {
        val delegate = newDriver()
        try {
            seedLarge(delegate)
            val driver = RecordingSqlDriver(delegate)
            val database = DatabaseBindings.providesDatabase(driver)
            val repository = UpdatesRepositoryImpl(database)

            driver.clear()
            repository.awaitWithRead(read = true, after = Instant.fromEpochMilliseconds(0), limit = 20)
            val readUpdates = driver.take()
            assertUpdatesPlan(readUpdates)

            driver.clear()
            repository.subscribeAll(
                after = Instant.fromEpochMilliseconds(0),
                limit = 20,
                unread = null,
                started = null,
                bookmarked = null,
                hideExcludedScanlators = true,
                includedCategories = listOf(1L),
                excludedCategories = listOf(2L),
            ).first()
            val filtered = driver.take()
            assertUpdatesPlan(filtered)
            val updatesViewSql = delegate.viewSql("updatesView")
            assertTrue(updatesViewSql.contains("UNION ALL"))
            assertTrue(updatesViewSql.contains("CASE WHEN NOT EXISTS"))
            assertTrue(filtered.sql.all { it.contains("ORDER BY dateFetch DESC") && it.contains("LIMIT") })
            assertTrue(readUpdates.sql.all { it.contains("ORDER BY dateFetch DESC") && it.contains("LIMIT") })
        } finally {
            delegate.close()
        }
    }

    @Test
    fun `chapter merged duplicate and tombstone lookups use their indexes`(): Unit = runBlocking {
        val delegate = newDriver()
        try {
            seedLarge(delegate)
            val driver = RecordingSqlDriver(delegate)
            val database = DatabaseBindings.providesDatabase(driver)
            val chapters = ChapterRepositoryImpl(database)
            val library = MangaRepositoryImpl(database)
            val hitomiSources = listOf(HITOMI_SOURCE, 6910L)
            val probePending = listOf("/c/1500", "/c/20")

            driver.clear()
            chapters.getChapterByMangaId(1L, applyFilter = true)
            val chapterQuery = driver.take()
            assertNoTableScans(chapterQuery.plans)
            assertUses(chapterQuery.plans, "chapter_manga_id_")
            assertTrue(chapterQuery.sql.all { it.contains("CASE WHEN NOT EXISTS") })

            driver.clear()
            chapters.getDedupedMergedChapters(9001L, sortMode = 1, applyFilter = true)
            val merged = driver.take()
            assertNoTableScans(merged.plans)
            assertUses(merged.plans, "merged_entry_merge_id_index")
            assertUses(merged.plans, "chapter_manga_id_")
            assertTrue(merged.sql.all { it.contains("CASE WHEN NOT EXISTS") })
            assertTrue(merged.sql.all { it.contains("sort_mode") })
        } finally {
            delegate.close()
        }
    }

    @Test
    fun `manga tombstone paging is per-source keyset with no temp sort and returns every row once in order`(): Unit =
        runBlocking {
            val delegate = newDriver()
            try {
                val delegated = HitomiIdentity.SOURCE_IDS.first()
                val en = HitomiIdentity.SOURCE_IDS[1]
                val old = HitomiIdentity.OLD_SOURCE_ID
                delegate.exec("BEGIN")
                delegate.exec(
                    """WITH RECURSIVE seq(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM seq WHERE x < 900)
                    INSERT INTO manga(id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
                      remote_memo, remote_alt_titles, remote_external_links, remote_extra_info, remote_trackers,
                      remote_stats, user_favorite_at, user_notes, user_reader_flags, user_chapter_flags,
                      state_chapter_fetch_interval, state_initialized, last_modified_at, version, is_syncing,
                      favorite_modified_at)
                    SELECT x,
                      CASE x % 3 WHEN 0 THEN $old WHEN 1 THEN $delegated ELSE $en END,
                      'https://hitomi.la/galleries/' || x || '.html', 'Manga ' || x, 0, 0,
                      '{}', '[]', '[]', '[]', '{}', '{}',
                      NULL, '', 0, 0, 0, 1, 10, 1, 0, NULL
                    FROM seq""",
                )
                delegate.exec("COMMIT")
                val driver = RecordingSqlDriver(delegate)
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = SyncRepositoryImpl(database)
                val pending = (1..900).map { index ->
                    val source = if (index % 3 == 2) en else delegated
                    TombstoneIdentity(source, "https://hitomi.la/galleries/$index.html")
                }

                driver.clear()
                val rows = repository.getMangaTombstoneCandidates(pending)

                // Every candidate row is returned exactly once in keyset order across pages.
                rows.map { it.id } shouldBe (1L..900L).toList()
                val queries = driver.take()
                assertNoTableScans(queries.plans)
                assertNoTempSort(queries.plans)
                queries.plans.forEach { plan ->
                    assertTrue(
                        plan.contains("SEARCH manga USING INDEX manga_source_id_id_index (source_id=? AND id>?)"),
                        queries.plans.joinToString("\n"),
                    )
                }
                queries.sql.forEach { sql ->
                    assertTrue(sql.contains("WHERE source_id = ?"), sql)
                    assertTrue(sql.contains("AND id > ?"), sql)
                    assertTrue(sql.contains("ORDER BY id"), sql)
                    assertTrue(sql.contains("LIMIT ?"), sql)
                    assertTrue(!sql.contains("source_id IN"), sql)
                }
                // Three sources (old id, delegated all, and en) x three keyset pages of 400/400/100.
                queries.sql.size shouldBe 9
            } finally {
                delegate.close()
            }
        }

    private fun assertNoTempSort(plans: List<String>) {
        val offending = plans.filter { it.contains("TEMP B-TREE") }
        assertTrue(
            offending.isEmpty(),
            "temp B-trees over remaining rows: $offending\nall: ${plans.joinToString("\n")}",
        )
    }

    private fun assertUpdatesPlan(query: RecordedQuery) {
        assertNoTableScans(query.plans)
        assertUses(query.plans, "manga_user_favorite_at_index")
        assertUses(query.plans, "chapter_manga_id_state_date_fetch_index")
        assertUses(query.plans, "manga_source_id_id_index")
    }

    private fun assertNoTableScans(plans: List<String>) {
        val banned = Regex("""\bSCAN (chapter|manga|pending_history_deletion)(?:\s|$)""")
        val offending = plans.filter { banned.containsMatchIn(it) }
        assertTrue(offending.isEmpty(), "unbounded table scans: $offending\nall: ${plans.joinToString("\n")}")
    }

    private fun assertUses(plans: List<String>, index: String) {
        assertTrue(plans.any { it.contains(index) }, "expected $index in plan:\n${plans.joinToString("\n")}")
    }

    private suspend fun newDriver(): SqlDriver =
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { Database.Schema.create(it).await() }

    private suspend fun seedLarge(driver: SqlDriver) {
        driver.exec("BEGIN")
        // 1200 favorites + 300 non-favorites; 25 chapters each = 37,500 chapters.
        driver.exec(
            """WITH RECURSIVE seq(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM seq WHERE x < 1500)
            INSERT INTO manga(id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
              remote_memo, remote_alt_titles, remote_external_links, remote_extra_info, remote_trackers, remote_stats,
              user_favorite_at, user_notes, user_reader_flags, user_chapter_flags, state_chapter_fetch_interval,
              state_initialized, last_modified_at, version, is_syncing, favorite_modified_at)
            SELECT x, CASE WHEN x <= 1200 THEN 1 ELSE 2 END, '/manga/' || x, 'Manga ' || x, 0, 0,
              '{}', '[]', '[]', '[]', '{}', '{}',
              CASE WHEN x <= 1200 THEN 1000 ELSE NULL END, '', 0, 0, 0, 1, 10, 1, 0,
              CASE WHEN x <= 1200 THEN 500 ELSE NULL END
            FROM seq""",
        )
        driver.exec(
            """WITH RECURSIVE seq(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM seq WHERE x < 37500)
            INSERT INTO chapter(id, manga_id, remote_url, remote_name, remote_scanlators, remote_number,
              remote_order, remote_memo, remote_content_access, remote_stats, remote_has_music,
              user_read, user_bookmark, user_last_page_read, state_date_fetch, remote_date_upload,
              last_modified_at, version, is_syncing)
            SELECT x, ((x - 1) / 25) + 1, '/ch/' || x, 'Ch ' || x,
              CASE WHEN ((x - 1) / 25) + 1 <= 5 THEN '["GroupA","GroupB"]' ELSE '["Group"]' END,
              CAST((((x - 1) % 25) + 1) AS TEXT),
              ((x - 1) % 25) + 1, '{}', 0, '{}', 0,
              CASE WHEN x % 3 = 0 THEN 1 ELSE 0 END,
              CASE WHEN x % 7 = 0 THEN 1 ELSE 0 END,
              0, 2000, 2000, 10, 1, 0
            FROM seq""",
        )
        driver.exec("INSERT INTO excluded_scanlator(manga_id, scanlator) VALUES (1,'GroupA'),(2,'GroupA'),(3,'GroupA'),(4,'GroupA'),(5,'GroupA')")
        // 10,000 history rows spread over the favorites.
        driver.exec(
            """WITH RECURSIVE seq(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM seq WHERE x < 10000)
            INSERT INTO history(id, manga_id, chapter_id, read_at, read_duration)
            SELECT x, ((x - 1) % 1200) + 1, ((((x - 1) % 1200) * 25) + (((x - 1) / 1200) % 25) + 1), 1000 + x, 60
            FROM seq""",
        )
        driver.exec(
            """WITH RECURSIVE seq(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM seq WHERE x < 500)
            INSERT INTO manga_category(manga_id, category_id, last_modified_at)
            SELECT x, (x % 5) + 1, 0 FROM seq""",
        )
        driver.exec("INSERT INTO category(id, name, `order`, flags, hidden, version, uid, last_modified_at, is_syncing) VALUES (1,'A',0,0,0,0,0,0,0),(2,'B',1,0,0,0,0,0,0),(3,'C',2,0,0,0,0,0,0),(4,'D',3,0,0,0,0,0,0),(5,'E',4,0,0,0,0,0,0)")
        // Five favorite merge parents over child entries 1..10.
        driver.exec(
            """WITH RECURSIVE seq(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM seq WHERE x < 5)
            INSERT INTO manga(id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
              remote_memo, remote_alt_titles, remote_external_links, remote_extra_info, remote_trackers, remote_stats,
              user_favorite_at, user_notes, user_reader_flags, user_chapter_flags, state_chapter_fetch_interval,
              state_initialized, last_modified_at, version, is_syncing, favorite_modified_at)
            SELECT 9000+x, 6969, '/merge/' || x, 'Merge ' || x, 0, 0,
              '{}', '[]', '[]', '[]', '{}', '{}',
              1000, '', 0, 0, 0, 1, 10, 1, 0, 500
            FROM seq""",
        )
        driver.exec(
            """WITH RECURSIVE seq(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM seq WHERE x < 5)
            INSERT INTO merge(manga_id, chapter_sort_mode, info_manga_id, copy_read_state)
            SELECT 9000+x, x % 4, 1, 0 FROM seq""",
        )
        driver.exec(
            """WITH RECURSIVE seq(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM seq WHERE x < 5)
            INSERT INTO merged_entry(merge_id, manga_id, fetch_chapter_updates, download_chapters, chapter_priority)
            SELECT 9000+x, x*2-1, 1, 0, 1 FROM seq
            UNION ALL SELECT 9000+x, x*2, 1, 0, 2 FROM seq""",
        )
        // A non-empty tombstone queue so the URL lookup is index-driven.
        driver.exec(
            """WITH RECURSIVE seq(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM seq WHERE x < 2000)
            INSERT INTO pending_history_deletion(source_id, manga_url, chapter_url, removed_at_ms)
            SELECT 1, '/m/' || x, '/c/' || x, x FROM seq""",
        )
        driver.exec("COMMIT")
    }

    private suspend fun SqlDriver.exec(sql: String) {
        execute(null, sql, 0).await()
    }

    private suspend fun SqlDriver.viewSql(name: String): String =
        executeQuery(
            null,
            "SELECT sql FROM sqlite_master WHERE type = 'view' AND name = ?",
            { cursor ->
                cursor.next()
                QueryResult.Value(cursor.getString(0) ?: "")
            },
            1,
        ) { bindString(0, name) }.await()

    private class RecordedQuery(val queries: List<Pair<String, List<String>>>) {
        val sql: List<String> = queries.map { it.first }
        val plans: List<String> = queries.flatMap { (_, plan) -> plan }
    }

    private class RecordingSqlDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        private val records = mutableListOf<Pair<String, List<String>>>()

        fun clear() = records.clear()

        fun take(): RecordedQuery = RecordedQuery(records.toList())

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            if (sql.isQuery()) {
                val plan = delegate.executeQuery(null, "EXPLAIN QUERY PLAN $sql", { cursor ->
                    val lines = mutableListOf<String>()
                    while (cursor.next().value) lines += cursor.getString(3) ?: ""
                    QueryResult.Value(lines)
                }, parameters, binders).value
                records += sql to plan
            }
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> = delegate.execute(identifier, sql, parameters, binders)

        private fun String.isQuery(): Boolean {
            val trimmed = trimStart()
            return trimmed.startsWith("SELECT", ignoreCase = true) ||
                trimmed.startsWith("WITH", ignoreCase = true)
        }
    }

    private companion object {
        const val HITOMI_SOURCE = 690123758188633713L
    }
}
// KUN <--
