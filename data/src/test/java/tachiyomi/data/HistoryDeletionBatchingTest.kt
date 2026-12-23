// KUN -->
package tachiyomi.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.domain.history.model.HistoryUpdate
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The batched secondary-contention paths of the history deletion queue: bulk upserts cancel a
 * whole batch with one identity lookup and one pending lookup, removals queue raw identities in
 * one statement and only add canonical Hitomi aliases from the target rows, and "clear all" pages
 * the alias targets instead of materialising the whole history. The assertions count the real
 * statements the repository issues, so an N+1 regression fails here, and check the exact queue
 * rows left behind so a dropped or extra tombstone fails too.
 */
class HistoryDeletionBatchingTest {

    private val delegated = HitomiIdentity.SOURCE_IDS.first()
    private val canonical123 = "https://hitomi.la/galleries/123.html"

    @Test
    fun `bulk upsert batches identity lookup and cancels only its chapters' tombstones`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            fixture.insertManga(id = 1L, sourceId = 7L, url = "/m")
            listOf(11L, 12L, 13L).forEach { chapterId ->
                fixture.insertChapter(mangaId = 1L, chapterId = chapterId, url = "/m/ch$chapterId")
                fixture.insertHistory(
                    mangaId = 1L,
                    chapterId = chapterId,
                    historyId = 100L + chapterId,
                    readAt = 5_000L,
                )
            }
            fixture.repository.removeHistory(queueForSync = true, historyIds = listOf(111L, 112L, 113L))
            fixture.queuedKeys().size shouldBe 3

            fixture.driver.clear()
            fixture.repository.upsertHistory(
                listOf(
                    HistoryUpdate(
                        chapterId = 11L,
                        readAt = Instant.fromEpochMilliseconds(9_000L),
                        sessionReadDuration = 30L,
                    ),
                    HistoryUpdate(
                        chapterId = 12L,
                        readAt = Instant.fromEpochMilliseconds(9_100L),
                        sessionReadDuration = 40L,
                    ),
                    // Same chapter twice in one batch: the cancellation is still one lookup/key.
                    HistoryUpdate(
                        chapterId = 11L,
                        readAt = Instant.fromEpochMilliseconds(9_200L),
                        sessionReadDuration = 10L,
                    ),
                    // A chapter row that does not exist: upsert writes nothing and cancels nothing.
                    HistoryUpdate(
                        chapterId = 99_999L,
                        readAt = Instant.fromEpochMilliseconds(9_300L),
                        sessionReadDuration = 1L,
                    ),
                ),
            )

            // Only the chapter the batch did not re-read keeps its tombstone.
            fixture.queuedKeys() shouldBe listOf("7|/m|/m/ch13")
            fixture.readAtOf(111L) shouldBe 9_200L
            fixture.readDurationOf(111L) shouldBe 100L
            fixture.readAtOf(112L) shouldBe 9_100L
            fixture.readAtOf(113L) shouldBe null

            val queries = fixture.driver.queries()
            queries.size shouldBe 1
            val identityLookup = queries.single()
            assertTrue(identityLookup.sql.contains("WHERE chapter.id IN"), identityLookup.sql)
            // One delete per distinct cancelled key (11 and 12), not per update or duplicate.
            fixture.driver.statements.count {
                it.sql.contains("DELETE FROM pending_history_deletion") &&
                    it.sql.contains("WHERE source_id = ?")
            } shouldBe 2
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `batch re-read cancels canonical and legacy alias tombstones with one pending lookup`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            fixture.insertManga(id = 1L, sourceId = HitomiIdentity.OLD_SOURCE_ID, url = "/doujinshi/slug-123.html")
            listOf(11L, 12L, 13L).forEach { chapterId ->
                fixture.insertChapter(mangaId = 1L, chapterId = chapterId, url = "/m/ch$chapterId")
                fixture.insertHistory(
                    mangaId = 1L,
                    chapterId = chapterId,
                    historyId = 100L + chapterId,
                    readAt = 5_000L,
                )
            }
            fixture.repository.removeAllHistory(queueForSync = true) shouldBe true
            // A legacy alias row whose exact key is neither the raw nor the canonical one: it only
            // matches through canonicalizing its own identity.
            fixture.insertPendingHistoryDeletion(
                sourceId = HitomiIdentity.OLD_SOURCE_ID,
                mangaUrl = "/manga/other-slug-123.html",
                chapterUrl = "/m/ch11",
            )
            fixture.queuedKeys().size shouldBe 7

            fixture.driver.clear()
            fixture.repository.upsertHistory(
                listOf(
                    HistoryUpdate(
                        chapterId = 11L,
                        readAt = Instant.fromEpochMilliseconds(9_000L),
                        sessionReadDuration = 30L,
                    ),
                    HistoryUpdate(
                        chapterId = 12L,
                        readAt = Instant.fromEpochMilliseconds(9_100L),
                        sessionReadDuration = 40L,
                    ),
                ),
            )

            // Chapter 11's raw, canonical and extra legacy alias rows all go, as do chapter 12's;
            // chapter 13's raw and canonical rows remain.
            fixture.queuedKeys().toSet() shouldBe setOf(
                "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html|/m/ch13",
                "$delegated|$canonical123|/m/ch13",
            )

            val queries = fixture.driver.queries()
            // One batched identity lookup and one batched pending-by-chapter-url lookup.
            queries.size shouldBe 2
            assertTrue(queries.any { it.sql.contains("WHERE chapter.id IN") }, queries.joinToString("\n") { it.sql })
            val pendingLookup = queries.single { it.sql.contains("FROM pending_history_deletion") }
            assertTrue(pendingLookup.sql.contains("WHERE chapter_url IN"), pendingLookup.sql)
            assertTrue(
                queries.none { it.sql.contains("WHERE chapter_url = ?") },
                queries.joinToString("\n") { it.sql },
            )
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `clear all queues raw and canonical hitomi identities from one raw insert with one shared time`(): Unit =
        runBlocking {
            val fixture = Fixture()
            try {
                fixture.insertManga(id = 1L, sourceId = 7L, url = "/m")
                fixture.insertChapter(mangaId = 1L, chapterId = 11L, url = "/m/ch1")
                fixture.insertChapter(mangaId = 1L, chapterId = 12L, url = "/m/ch2")
                fixture.insertHistory(mangaId = 1L, chapterId = 11L, historyId = 101L, readAt = 5_000L)
                // An already-reset row must not be queued by clear all.
                fixture.insertHistory(mangaId = 1L, chapterId = 12L, historyId = 102L, readAt = null)

                fixture.insertManga(id = 2L, sourceId = HitomiIdentity.OLD_SOURCE_ID, url = "/doujinshi/slug-123.html")
                fixture.insertChapter(mangaId = 2L, chapterId = 21L, url = "/m/ch21")
                fixture.insertHistory(mangaId = 2L, chapterId = 21L, historyId = 201L, readAt = 5_000L)

                fixture.insertManga(id = 3L, sourceId = delegated, url = "https://hitomi.la/galleries/456.html")
                fixture.insertChapter(mangaId = 3L, chapterId = 31L, url = "/m/ch31")
                fixture.insertHistory(mangaId = 3L, chapterId = 31L, historyId = 301L, readAt = 5_000L)

                fixture.insertManga(id = 4L, sourceId = delegated, url = "/manga/gallery-789.html")
                fixture.insertChapter(mangaId = 4L, chapterId = 41L, url = "/m/ch41")
                fixture.insertHistory(mangaId = 4L, chapterId = 41L, historyId = 401L, readAt = 5_000L)

                fixture.driver.clear()
                val before = Clock.System.now().toEpochMilliseconds()
                fixture.repository.removeAllHistory(queueForSync = true) shouldBe true
                val after = Clock.System.now().toEpochMilliseconds()

                val expected = setOf(
                    "7|/m|/m/ch1",
                    "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html|/m/ch21",
                    "$delegated|$canonical123|/m/ch21",
                    "$delegated|https://hitomi.la/galleries/456.html|/m/ch31",
                    "$delegated|/manga/gallery-789.html|/m/ch41",
                    "$delegated|https://hitomi.la/galleries/789.html|/m/ch41",
                )
                fixture.queuedKeys().toSet() shouldBe expected
                fixture.queuedTimes().toSet().size shouldBe 1
                fixture.queuedTimes().toSet().single().let { (it in before..after) shouldBe true }
                fixture.readAtOf(101L) shouldBe null
                fixture.readAtOf(201L) shouldBe null
                fixture.readAtOf(301L) shouldBe null
                fixture.readAtOf(401L) shouldBe null
                fixture.readAtOf(102L) shouldBe null

                // One bulk raw insert plus one VALUES insert for each differing canonical alias
                // (the old-id row and the legacy delegated URL row).
                val statements = fixture.driver.statements
                val bulk = statements.filter {
                    it.sql.contains("INSERT OR IGNORE INTO pending_history_deletion") &&
                        it.sql.contains("FROM history")
                }
                bulk.size shouldBe 1
                val aliasInserts = statements.filter {
                    it.sql.contains("INSERT OR IGNORE INTO pending_history_deletion") &&
                        it.sql.contains("VALUES")
                }
                aliasInserts.size shouldBe 2
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `clear all pages beyond the alias page bound without losing canonical tombstones`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            val total = 405
            fixture.delegate.execute(null, "BEGIN", 0).await()
            for (index in 1..total) {
                fixture.insertManga(
                    id = index.toLong(),
                    sourceId = HitomiIdentity.OLD_SOURCE_ID,
                    url = "/doujinshi/slug-$index.html",
                )
                fixture.insertChapter(mangaId = index.toLong(), chapterId = 1_000L + index, url = "/m/ch$index")
                fixture.insertHistory(
                    mangaId = index.toLong(),
                    chapterId = 1_000L + index,
                    historyId = 2_000L + index,
                    readAt = 5_000L,
                )
            }
            fixture.delegate.execute(null, "COMMIT", 0).await()

            fixture.driver.clear()
            fixture.repository.removeAllHistory(queueForSync = true) shouldBe true

            // Each legacy row contributes its raw row and its canonical alias, across two pages.
            fixture.queuedKeys().size shouldBe total * 2
            val canonicalLast = "https://hitomi.la/galleries/$total.html"
            fixture.queuedKeys().contains("$delegated|$canonicalLast|/m/ch$total") shouldBe true
            fixture.queuedTimes().toSet().size shouldBe 1
            val aliasPages = fixture.driver.queries().filter {
                it.sql.contains("FROM history") && it.sql.contains("CROSS JOIN chapter")
            }
            // 405 targets with a 400-row page: two keyset pages, the second starting after page one.
            aliasPages.size shouldBe 2
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `per manga and per entry removals bulk queue raw identities and their aliases`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            fixture.insertManga(id = 1L, sourceId = HitomiIdentity.OLD_SOURCE_ID, url = "/doujinshi/slug-123.html")
            listOf(11L, 12L).forEach { chapterId ->
                fixture.insertChapter(mangaId = 1L, chapterId = chapterId, url = "/m/ch$chapterId")
                fixture.insertHistory(
                    mangaId = 1L,
                    chapterId = chapterId,
                    historyId = 100L + chapterId,
                    readAt = 5_000L,
                )
            }
            fixture.insertManga(id = 2L, sourceId = 7L, url = "/n")
            fixture.insertChapter(mangaId = 2L, chapterId = 21L, url = "/n/ch21")
            fixture.insertHistory(mangaId = 2L, chapterId = 21L, historyId = 201L, readAt = 6_000L)
            fixture.insertManga(id = 3L, sourceId = 7L, url = "/o")
            fixture.insertChapter(mangaId = 3L, chapterId = 31L, url = "/o/ch31")
            fixture.insertHistory(mangaId = 3L, chapterId = 31L, historyId = 301L, readAt = 7_000L)

            fixture.driver.clear()
            val beforeManga = Clock.System.now().toEpochMilliseconds()
            fixture.repository.removeHistoryByMangaIds(queueForSync = true, mangaIds = listOf(1L))
            val afterManga = Clock.System.now().toEpochMilliseconds()

            fixture.queuedKeys().toSet() shouldBe setOf(
                "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html|/m/ch11",
                "$delegated|$canonical123|/m/ch11",
                "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html|/m/ch12",
                "$delegated|$canonical123|/m/ch12",
            )
            // One raw statement for both targets, only the two canonical aliases via VALUES.
            fixture.driver.statements.count {
                it.sql.contains("INSERT OR IGNORE INTO pending_history_deletion") &&
                    it.sql.contains("WHERE history.manga_id IN")
            } shouldBe 1
            fixture.driver.statements.count {
                it.sql.contains("INSERT OR IGNORE INTO pending_history_deletion") &&
                    it.sql.contains("VALUES")
            } shouldBe 2
            val mangaTimes = fixture.queuedKeysWithTimes().filterKeys { it.endsWith("/m/ch11") || it.endsWith("/m/ch12") }
            mangaTimes.values.toSet().size shouldBe 1
            mangaTimes.values.toSet().single().let { (it in beforeManga..afterManga) shouldBe true }
            // The other mangas are untouched.
            fixture.readAtOf(201L) shouldBe 6_000L
            fixture.readAtOf(301L) shouldBe 7_000L

            fixture.driver.clear()
            fixture.repository.removeHistory(queueForSync = true, historyIds = listOf(201L, 301L))

            fixture.queuedKeys().toSet() shouldBe setOf(
                "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html|/m/ch11",
                "$delegated|$canonical123|/m/ch11",
                "${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html|/m/ch12",
                "$delegated|$canonical123|/m/ch12",
                "7|/n|/n/ch21",
                "7|/o|/o/ch31",
            )
            fixture.driver.statements.count {
                it.sql.contains("INSERT OR IGNORE INTO pending_history_deletion") &&
                    it.sql.contains("WHERE history.id IN")
            } shouldBe 1
            // Non-Hitomi rows add no alias row.
            fixture.driver.statements.count {
                it.sql.contains("INSERT OR IGNORE INTO pending_history_deletion") &&
                    it.sql.contains("VALUES")
            } shouldBe 0
            fixture.readAtOf(201L) shouldBe null
            fixture.readAtOf(301L) shouldBe null
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `batched history deletion helpers stay on primary-key lookups without temp sorts`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            fixture.insertManga(id = 1L, sourceId = 7L, url = "/m")
            fixture.insertChapter(mangaId = 1L, chapterId = 11L, url = "/m/ch1")
            fixture.insertHistory(mangaId = 1L, chapterId = 11L, historyId = 101L, readAt = 5_000L)

            fixture.driver.clear()
            fixture.database.historyQueries
                .getChapterHistoryIdentitiesByChapterIds(listOf(11L, 12L))
                .awaitAsList()
            val identities = fixture.driver.queries().single()
            assertTrue(
                identities.plan.any { it.contains("SEARCH chapter USING INTEGER PRIMARY KEY") },
                identities.plan.joinToString("\n"),
            )
            assertTrue(
                identities.plan.any { it.contains("SEARCH manga USING INTEGER PRIMARY KEY") },
                identities.plan.joinToString("\n"),
            )
            assertTrue(
                identities.plan.none { it.contains("SCAN ") },
                identities.plan.joinToString("\n"),
            )

            fixture.driver.clear()
            fixture.database.historyQueries
                .getHistoryDeletionTargetsPageAfterId(
                    afterId = 0L,
                    sourceIds = HitomiIdentity.CANONICAL_SOURCE_IDS,
                    limit = 400L,
                )
                .awaitAsList()
            val targets = fixture.driver.queries().single()
            assertTrue(
                targets.plan.any { it.contains("SEARCH history USING INTEGER PRIMARY KEY") },
                targets.plan.joinToString("\n"),
            )
            assertTrue(
                targets.plan.any { it.contains("SEARCH chapter USING INTEGER PRIMARY KEY") },
                targets.plan.joinToString("\n"),
            )
            assertTrue(
                targets.plan.any { it.contains("SEARCH manga USING INTEGER PRIMARY KEY") },
                targets.plan.joinToString("\n"),
            )
            assertTrue(
                targets.plan.none { it.contains("SCAN ") || it.contains("TEMP B-TREE") },
                targets.plan.joinToString("\n"),
            )
        } finally {
            fixture.close()
        }
    }

    private class Fixture {
        val delegate: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val driver = RecordingSqlDriver(delegate)
        val database = DatabaseBindings.providesDatabase(driver)
        val repository = HistoryRepositoryImpl(database)

        init {
            runBlocking {
                delegate.execute(null, "PRAGMA foreign_keys = ON", 0).await()
                Database.Schema.create(delegate).await()
            }
        }

        fun close() = delegate.close()

        suspend fun insertManga(id: Long, sourceId: Long, url: String) {
            delegate.execute(
                null,
                """
                INSERT INTO manga(
                    id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
                    remote_memo, user_notes, user_reader_flags, user_chapter_flags,
                    state_chapter_fetch_interval, state_initialized, remote_cover,
                    state_cover_last_modified, last_modified_at, version, is_syncing,
                    user_favorite_at, favorite_modified_at, remote_alt_titles, remote_external_links, remote_extra_info, remote_trackers, remote_stats) VALUES (
                    $id, $sourceId, '$url', 'Title', 0, 0,
                    '{}', '', 0, 0,
                    0, 1, NULL,
                    123, 10, 1, 0,
                    1000, 500, '[]', '[]', '[]', '{}', '{}')
                """.trimIndent(),
                0,
            ).await()
        }

        suspend fun insertChapter(mangaId: Long, chapterId: Long, url: String) {
            delegate.execute(
                null,
                """
                INSERT INTO chapter(
                    id, manga_id, remote_url, remote_name, remote_number,
                    remote_order, remote_memo, user_read, user_bookmark,
                    user_last_page_read, state_date_fetch,
                    remote_date_upload, last_modified_at, version, is_syncing, remote_scanlators, remote_content_access, remote_stats, remote_has_music) VALUES (
                    $chapterId, $mangaId, '$url', 'Chapter', 1.0,
                    1, '{}', 0, 0,
                    0, 2000,
                    2000, 10, 1, 0, '[]', 0, '{}', 0)
                """.trimIndent(),
                0,
            ).await()
        }

        suspend fun insertHistory(mangaId: Long, chapterId: Long, historyId: Long, readAt: Long?) {
            delegate.execute(
                null,
                "INSERT INTO history(id, manga_id, chapter_id, read_at, read_duration) " +
                    "VALUES ($historyId, $mangaId, $chapterId, ${readAt ?: "NULL"}, 60)",
                0,
            ).await()
        }

        suspend fun insertPendingHistoryDeletion(
            sourceId: Long,
            mangaUrl: String,
            chapterUrl: String,
            removedAtMs: Long = 1_700_000_000_000L,
        ) {
            delegate.execute(
                null,
                "INSERT INTO pending_history_deletion(source_id, manga_url, chapter_url, removed_at_ms) " +
                    "VALUES ($sourceId, '$mangaUrl', '$chapterUrl', $removedAtMs)",
                0,
            ).await()
        }

        fun queuedKeys(): List<String> = strings(
            "SELECT source_id || '|' || manga_url || '|' || chapter_url " +
                "FROM pending_history_deletion ORDER BY id",
        )

        fun queuedKeysWithTimes(): Map<String, Long> = delegate.executeQuery(
            null,
            "SELECT source_id || '|' || manga_url || '|' || chapter_url, removed_at_ms " +
                "FROM pending_history_deletion",
            { cursor ->
                val values = mutableMapOf<String, Long>()
                while (cursor.next().value) {
                    values[cursor.getString(0)!!] = cursor.getLong(1)!!
                }
                QueryResult.Value(values.toMap())
            },
            0,
        ).value

        fun queuedTimes(): List<Long> = longs("SELECT removed_at_ms FROM pending_history_deletion ORDER BY id")

        fun readAtOf(historyId: Long): Long? =
            nullableLongs("SELECT read_at FROM history WHERE id = $historyId").firstOrNull()

        fun readDurationOf(historyId: Long): Long =
            longs("SELECT read_duration FROM history WHERE id = $historyId").single()

        private fun longs(sql: String): List<Long> = nullableLongs(sql).filterNotNull()

        private fun strings(sql: String): List<String> = delegate.executeQuery(
            null,
            sql,
            { cursor ->
                val values = mutableListOf<String>()
                while (cursor.next().value) values += cursor.getString(0)!!
                QueryResult.Value(values.toList())
            },
            0,
        ).value

        private fun nullableLongs(sql: String): List<Long?> = delegate.executeQuery(
            null,
            sql,
            { cursor ->
                val values = mutableListOf<Long?>()
                while (cursor.next().value) values += cursor.getLong(0)
                QueryResult.Value(values.toList())
            },
            0,
        ).value
    }

    private data class RecordedStatement(
        val sql: String,
        val plan: List<String>,
        val isQuery: Boolean,
    )

    private class RecordingSqlDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        val statements = mutableListOf<RecordedStatement>()

        fun clear() = statements.clear()

        fun queries(): List<RecordedStatement> = statements.filter { it.isQuery }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            val plan = delegate.executeQuery(null, "EXPLAIN QUERY PLAN $sql", { cursor ->
                val lines = mutableListOf<String>()
                while (cursor.next().value) lines += cursor.getString(3) ?: ""
                QueryResult.Value(lines.toList())
            }, parameters, binders).value
            statements += RecordedStatement(sql, plan, isQuery = true)
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            statements += RecordedStatement(sql, emptyList(), isQuery = false)
            return delegate.execute(identifier, sql, parameters, binders)
        }
    }
}
// KUN <--
