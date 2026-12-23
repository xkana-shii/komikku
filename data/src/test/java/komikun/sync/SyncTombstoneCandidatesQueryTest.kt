package komikun.sync

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.sync.SyncRepositoryImpl
import tachiyomi.domain.chapter.model.Chapter
import kotlin.time.Instant

class SyncTombstoneCandidatesQueryTest {

    private val delegated = HitomiIdentity.SOURCE_IDS.first()
    private val canonical = "https://hitomi.la/galleries/123.html"
    private val legacy = "/doujinshi/slug-123.html"

    @Test
    fun `manga candidate lookup returns only rows matching the normalized pending identity`() = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.insertManga(1L, delegated, canonical, lastModifiedAt = 800L)
            driver.insertManga(2L, HitomiIdentity.OLD_SOURCE_ID, legacy, lastModifiedAt = 700L)
            driver.insertManga(3L, delegated, "https://hitomi.la/galleries/999.html", lastModifiedAt = 900L)
            driver.insertManga(4L, 42L, "/x", lastModifiedAt = 600L)
            val repository = SyncRepositoryImpl(database)

            val candidates = repository.getMangaTombstoneCandidates(
                listOf(TombstoneIdentity(HitomiIdentity.OLD_SOURCE_ID, legacy)),
            )

            // Both the canonical row and the legacy alias share the pending gallery identity; the
            // unrelated gallery and non-Hitomi row are never returned.
            assertEquals(setOf(1L, 2L), candidates.map { it.id }.toSet())
            assertEquals(800L, candidates.single { it.id == 1L }.lastModifiedAt)
            assertEquals(700L, candidates.single { it.id == 2L }.lastModifiedAt)
            assertEquals(
                setOf(delegated to canonical),
                candidates.map { HitomiIdentity.normalizeIdentity(it.sourceId, it.url) }.toSet(),
            )

            val nonHitomi = repository.getMangaTombstoneCandidates(listOf(TombstoneIdentity(42L, "/x")))
            assertEquals(listOf(4L), nonHitomi.map { it.id })

            assertTrue(repository.getMangaTombstoneCandidates(emptyList()).isEmpty())
            assertTrue(
                repository.getMangaTombstoneCandidates(listOf(TombstoneIdentity(42L, "/missing"))).isEmpty(),
            )
        } finally {
            driver.close()
        }
    }

    @Test
    fun `chapter candidate lookup is bounded to candidate manga ids and pending urls`() = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.insertManga(1L, delegated, canonical, lastModifiedAt = 800L)
            driver.insertManga(2L, delegated, "https://hitomi.la/galleries/999.html", lastModifiedAt = 900L)
            val chapterRepository = ChapterRepositoryImpl(database)
            chapterRepository.addAll(
                listOf(
                    chapter(1L, "/c1", 555L),
                    chapter(1L, "/c2", 556L),
                    chapter(2L, "/c1", 777L),
                ),
            )

            val candidates = chapterRepository.getChapterTombstoneCandidates(
                mangaIds = listOf(1L),
                chapterUrls = listOf("/c1", "/c2", "/c3"),
            )

            // Only manga 1's rows whose URL is one of the pending chapter URLs are selected.
            assertEquals(setOf(1L to "/c1", 1L to "/c2"), candidates.map { it.mangaId to it.url }.toSet())
            assertEquals(555L, candidates.single { it.url == "/c1" }.lastModifiedAt)

            val narrowed = chapterRepository.getChapterTombstoneCandidates(
                mangaIds = listOf(1L),
                chapterUrls = listOf("/c1"),
            )
            assertEquals(listOf(1L to "/c1"), narrowed.map { it.mangaId to it.url })

            assertTrue(chapterRepository.getChapterTombstoneCandidates(emptyList(), listOf("/c1")).isEmpty())
            assertTrue(chapterRepository.getChapterTombstoneCandidates(listOf(1L), emptyList()).isEmpty())
        } finally {
            driver.close()
        }
    }

    @Test
    fun `manga candidate lookup matches legacy canonical old-source and type-path aliases both ways`() = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            driver.insertManga(1L, delegated, canonical, lastModifiedAt = 800L)
            driver.insertManga(2L, delegated, "/manga/gallery-123.html", lastModifiedAt = 810L)
            driver.insertManga(3L, HitomiIdentity.OLD_SOURCE_ID, legacy, lastModifiedAt = 820L)
            driver.insertManga(4L, delegated, "/imageset/anything-123.html", lastModifiedAt = 830L)
            driver.insertManga(5L, delegated, "/doujinshi/slug-999.html", lastModifiedAt = 900L)
            driver.insertManga(6L, 42L, legacy, lastModifiedAt = 910L)
            driver.insertManga(7L, HitomiIdentity.OLD_SOURCE_ID, canonical, lastModifiedAt = 840L)
            driver.insertManga(11L, 42L, canonical, lastModifiedAt = 920L)
            val repository = SyncRepositoryImpl(database)

            // A pending legacy key matches live canonical, legacy, type-path and old-source rows.
            val fromLegacy = repository.getMangaTombstoneCandidates(
                listOf(TombstoneIdentity(HitomiIdentity.OLD_SOURCE_ID, legacy)),
            )
            assertEquals(setOf(1L, 2L, 3L, 4L, 7L), fromLegacy.map { it.id }.toSet())
            assertEquals(810L, fromLegacy.single { it.id == 2L }.lastModifiedAt)
            assertEquals(820L, fromLegacy.single { it.id == 3L }.lastModifiedAt)

            // A pending canonical key matches the same alias directions in reverse.
            val fromCanonical = repository.getMangaTombstoneCandidates(
                listOf(TombstoneIdentity(delegated, canonical)),
            )
            assertEquals(setOf(1L, 2L, 3L, 4L, 7L), fromCanonical.map { it.id }.toSet())
            assertEquals(
                setOf(delegated to canonical),
                fromCanonical.map { HitomiIdentity.normalizeIdentity(it.sourceId, it.url) }.toSet(),
            )

            // A non-Hitomi source with a Hitomi-looking URL stays exact and never matches the
            // Hitomi rows.
            val nonHitomi = repository.getMangaTombstoneCandidates(
                listOf(TombstoneIdentity(42L, legacy)),
            )
            assertEquals(listOf(6L), nonHitomi.map { it.id })
            assertEquals(
                listOf(11L),
                repository.getMangaTombstoneCandidates(
                    listOf(TombstoneIdentity(42L, canonical)),
                ).map { it.id },
            )

            // Malformed/unparseable Hitomi URLs stay exact after source normalization.
            driver.insertManga(8L, delegated, "/favicon.ico", lastModifiedAt = 950L)
            driver.insertManga(9L, HitomiIdentity.OLD_SOURCE_ID, "/favicon.ico", lastModifiedAt = 960L)
            val malformed = repository.getMangaTombstoneCandidates(
                listOf(TombstoneIdentity(HitomiIdentity.OLD_SOURCE_ID, "/favicon.ico")),
            )
            assertEquals(setOf(8L, 9L), malformed.map { it.id }.toSet())
            assertTrue(
                repository.getMangaTombstoneCandidates(
                    listOf(TombstoneIdentity(42L, "/favicon.ico")),
                ).isEmpty(),
            )
        } finally {
            driver.close()
        }
    }

    @Test
    fun `manga candidate lookup pages past 400 hitomi rows and chunks 400-plus exact identities`() =
        runBlocking {
            val driver = RecordingSqlDriver(newDriver())
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                for (index in 1..405) {
                    val url = if (index == 405) {
                        "/doujinshi/slug-405.html"
                    } else {
                        "https://hitomi.la/galleries/$index.html"
                    }
                    val source = if (index == 405) HitomiIdentity.OLD_SOURCE_ID else delegated
                    driver.insertManga(index.toLong(), source, url, lastModifiedAt = 1_000L + index)
                }
                driver.insertManga(1_000L, 42L, "/last-url", lastModifiedAt = 2_000L)
                val repository = SyncRepositoryImpl(database)
                val bound = SyncRepositoryImpl.MAX_TOMBSTONE_BOUND_IDS
                assertEquals(400, bound)

                driver.queries.clear()
                val paginated = repository.getMangaTombstoneCandidates(
                    listOf(
                        TombstoneIdentity(delegated, "https://hitomi.la/galleries/1.html"),
                        TombstoneIdentity(delegated, "https://hitomi.la/galleries/405.html"),
                    ),
                )
                // Row 405 is past the first 400-row page and is an old-source legacy alias.
                assertEquals(setOf(1L, 405L), paginated.map { it.id }.toSet())
                assertEquals(1_001L, paginated.single { it.id == 1L }.lastModifiedAt)
                assertEquals(1_405L, paginated.single { it.id == 405L }.lastModifiedAt)

                // One keyset page per candidate source, then one keyset continuation per source;
                // no IN list and no per-gallery LIKE query is issued.
                assertEquals(4, driver.queries.size)
                driver.queries.forEach { query ->
                    assertTrue(query.sql.contains("WHERE source_id = ?"))
                    assertTrue(query.sql.contains("AND id > ?"))
                    assertTrue(query.sql.contains("ORDER BY id"))
                    assertTrue(query.sql.contains("LIMIT ?"))
                    assertTrue(!query.sql.contains("source_id IN"))
                    assertEquals(3, query.parameterCount)
                }
                assertEquals(
                    listOf(
                        listOf(HitomiIdentity.OLD_SOURCE_ID, 0L, bound.toLong()),
                        listOf(delegated, 0L, bound.toLong()),
                        listOf(HitomiIdentity.OLD_SOURCE_ID, bound.toLong(), bound.toLong()),
                        listOf(delegated, bound.toLong(), bound.toLong()),
                    ),
                    driver.queries.map { it.bound },
                )
                assertTrue(
                    driver.queries.none { it.sql.contains("LIKE", ignoreCase = true) },
                )

                val pending = (0 until 404).map { TombstoneIdentity(42L, "/bulk/$it") } +
                    TombstoneIdentity(42L, "/last-url")
                assertEquals(405, pending.size)
                driver.queries.clear()
                val chunked = repository.getMangaTombstoneCandidates(pending)
                assertEquals(listOf(1_000L), chunked.map { it.id })

                // Non-Hitomi identities are exact UNIQUE(source_id, remote_url) lookups batched
                // into two chunks (400 + 5), never a source x URL cross-product or LIKE scan.
                assertEquals(2, driver.queries.size)
                val firstChunk = driver.queries[0]
                val secondChunk = driver.queries[1]
                assertTrue(firstChunk.sql.contains("WHERE source_id = ?"))
                assertTrue(firstChunk.sql.contains("AND remote_url IN"))
                assertTrue(
                    driver.queries.none { it.sql.contains("LIKE", ignoreCase = true) },
                )
                assertEquals(bound + 1, firstChunk.parameterCount)
                assertEquals(5 + 1, secondChunk.parameterCount)
                assertEquals(42L, firstChunk.bound.first())
                assertEquals(42L, secondChunk.bound.first())
                val firstUrls = firstChunk.bound.drop(1).filterIsInstance<String>()
                val secondUrls = secondChunk.bound.drop(1).filterIsInstance<String>()
                assertEquals(bound, firstUrls.size)
                assertEquals(5, secondUrls.size)
                assertTrue(firstUrls.toSet().intersect(secondUrls.toSet()).isEmpty())
                assertEquals(
                    pending.map { it.url }.toSet(),
                    (firstUrls + secondUrls).toSet(),
                )
            } finally {
                driver.close()
            }
        }

    @Test
    fun `chapter candidate lookup pages 400-plus chapters and chunks 400-plus manga ids`() =
        runBlocking {
            val driver = RecordingSqlDriver(newDriver())
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                driver.insertManga(1L, delegated, canonical, lastModifiedAt = 800L)
                driver.insertManga(405L, delegated, "https://hitomi.la/galleries/405.html", lastModifiedAt = 900L)
                val chapterRepository = ChapterRepositoryImpl(database)
                val chapters = (1..401).map { index ->
                    chapter(1L, "/c/$index", lastModifiedAt = 1_000L + index)
                } + chapter(405L, "/late", lastModifiedAt = 2_000L)
                chapterRepository.addAll(chapters)
                val bound = ChapterRepositoryImpl.MAX_TOMBSTONE_BOUND_IDS
                assertEquals(400, bound)
                val sortedManga1Urls = (1..401).map { "/c/$it" }.sorted()

                driver.queries.clear()
                val candidates = chapterRepository.getChapterTombstoneCandidates(
                    mangaIds = (1L..405L).toList(),
                    chapterUrls = listOf("/c/401", "/late", "/missing"),
                )

                assertEquals(
                    setOf(1L to "/c/401", 405L to "/late"),
                    candidates.map { it.mangaId to it.url }.toSet(),
                )
                assertEquals(1_401L, candidates.single { it.url == "/c/401" }.lastModifiedAt)
                assertEquals(2_000L, candidates.single { it.url == "/late" }.lastModifiedAt)

                // Two manga-id chunks (400 + 5); the first chunk pages twice through its 401
                // chapters with a keyset cursor and the second chunk finishes in one bounded page.
                assertEquals(3, driver.queries.size)
                driver.queries.forEach { query ->
                    assertTrue(query.sql.contains("WHERE manga_id IN"))
                    assertTrue(query.sql.contains("ORDER BY manga_id, remote_url"))
                    assertTrue(query.sql.contains("LIMIT ?"))
                    assertTrue(!query.sql.contains("LIKE", ignoreCase = true))
                }
                val firstChunkPageOne = driver.queries[0]
                val firstChunkPageTwo = driver.queries[1]
                val secondChunk = driver.queries[2]
                assertEquals(bound + 4, firstChunkPageOne.parameterCount)
                assertEquals((1L..bound.toLong()).toList(), firstChunkPageOne.bound.take(bound))
                assertEquals(
                    listOf(0L, 0L, "", bound.toLong()),
                    firstChunkPageOne.bound.drop(bound),
                )
                assertEquals((1L..bound.toLong()).toList(), firstChunkPageTwo.bound.take(bound))
                assertEquals(
                    listOf(1L, 1L, sortedManga1Urls[bound - 1], bound.toLong()),
                    firstChunkPageTwo.bound.drop(bound),
                )
                assertEquals(
                    (bound + 1L..405L).toList(),
                    secondChunk.bound.take(5),
                )
                assertEquals(
                    listOf(0L, 0L, "", bound.toLong()),
                    secondChunk.bound.drop(5),
                )
            } finally {
                driver.close()
            }
        }

    @Test
    fun `MAX_TOMBSTONE_BOUND_IDS paging returns an exact boundary page without skipping rows`() =
        runBlocking {
            val driver = RecordingSqlDriver(newDriver())
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val bound = SyncRepositoryImpl.MAX_TOMBSTONE_BOUND_IDS
                for (index in 1..bound) {
                    driver.insertManga(
                        index.toLong(),
                        delegated,
                        "https://hitomi.la/galleries/$index.html",
                        lastModifiedAt = 1_000L + index,
                    )
                }
                val repository = SyncRepositoryImpl(database)
                driver.queries.clear()
                val candidates = repository.getMangaTombstoneCandidates(
                    listOf(TombstoneIdentity(delegated, "https://hitomi.la/galleries/$bound.html")),
                )

                assertEquals(listOf(bound.toLong()), candidates.map { it.id })
                // The empty old-source query is dropped after the first page; the delegated source
                // is queried again to prove the boundary page is exhausted.
                assertEquals(3, driver.queries.size)
                assertEquals(
                    listOf(HitomiIdentity.OLD_SOURCE_ID, 0L, bound.toLong()),
                    driver.queries[0].bound,
                )
                assertEquals(
                    listOf(delegated, 0L, bound.toLong()),
                    driver.queries[1].bound,
                )
                assertEquals(
                    listOf(delegated, bound.toLong(), bound.toLong()),
                    driver.queries[2].bound,
                )

                val chapterRepository = ChapterRepositoryImpl(database)
                chapterRepository.addAll(
                    (1..bound).map { index -> chapter(1L, "/c/$index", lastModifiedAt = 1_000L + index) },
                )
                driver.queries.clear()
                val chapterCandidates = chapterRepository.getChapterTombstoneCandidates(
                    mangaIds = listOf(1L),
                    chapterUrls = listOf("/c/$bound"),
                )

                assertEquals(listOf(1L to "/c/$bound"), chapterCandidates.map { it.mangaId to it.url })
                assertEquals(2, driver.queries.size)
                assertEquals(1 + 4, driver.queries[0].parameterCount)
                assertEquals(listOf(1L, 0L, 0L, "", bound.toLong()), driver.queries[0].bound)
                assertEquals(1 + 4, driver.queries[1].parameterCount)
                val sortedChapterUrls = (1..bound).map { "/c/$it" }.sorted()
                assertEquals(
                    listOf(1L, 1L, 1L, sortedChapterUrls.last(), bound.toLong()),
                    driver.queries[1].bound,
                )
            } finally {
                driver.close()
            }
        }

    @Test
    fun `multi-source manga candidate paging returns every row once in order with bounded per-source pages`() =
        runBlocking {
            val driver = RecordingSqlDriver(newDriver())
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val delegated = HitomiIdentity.SOURCE_IDS.first()
                val en = HitomiIdentity.SOURCE_IDS[1]
                val old = HitomiIdentity.OLD_SOURCE_ID
                driver.execute(null, "BEGIN", 0, null).await()
                for (index in 1..900) {
                    val source = when (index % 3) {
                        0 -> old
                        1 -> delegated
                        else -> en
                    }
                    driver.insertManga(
                        index.toLong(),
                        source,
                        "https://hitomi.la/galleries/$index.html",
                        lastModifiedAt = 1_000L + index,
                    )
                }
                driver.execute(null, "COMMIT", 0, null).await()
                val repository = SyncRepositoryImpl(database)
                val bound = SyncRepositoryImpl.MAX_TOMBSTONE_BOUND_IDS
                val pending = (1..900).map { index ->
                    val source = if (index % 3 == 2) en else delegated
                    TombstoneIdentity(source, "https://hitomi.la/galleries/$index.html")
                }

                driver.queries.clear()
                val candidates = repository.getMangaTombstoneCandidates(pending)

                // Every matching live row is returned exactly once, in global keyset order.
                assertEquals((1L..900L).toList(), candidates.map { it.id })
                assertEquals(900, candidates.map { it.id }.toSet().size)

                // Three sources x three keyset pages (400, 400, 100), each query bounded by LIMIT
                // and the next page's cursor; no IN list or temp-sortable global ordering.
                assertEquals(9, driver.queries.size)
                val expectedSourcesPerPage = listOf(old, delegated, en)
                driver.queries.forEachIndexed { index, query ->
                    assertTrue(query.sql.contains("WHERE source_id = ?"), query.sql)
                    assertTrue(query.sql.contains("AND id > ?"), query.sql)
                    assertTrue(query.sql.contains("ORDER BY id"), query.sql)
                    assertTrue(query.sql.contains("LIMIT ?"), query.sql)
                    assertTrue(!query.sql.contains("source_id IN"), query.sql)
                    assertTrue(!query.sql.contains("LIKE", ignoreCase = true), query.sql)
                    assertEquals(3, query.parameterCount)
                    val page = index / expectedSourcesPerPage.size
                    val source = expectedSourcesPerPage[index % expectedSourcesPerPage.size]
                    assertEquals(
                        listOf(source, page * bound.toLong(), bound.toLong()),
                        query.bound,
                    )
                }
            } finally {
                driver.close()
            }
        }

    private class RecordingSqlDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        val queries = mutableListOf<RecordedQuery>()

        class RecordedQuery(val sql: String, val parameterCount: Int) {
            val bindings = mutableMapOf<Int, Any?>()

            /** Bound values in bind-index order. */
            val bound: List<Any?> get() = bindings.toSortedMap().values.toList()
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            val record = RecordedQuery(sql, parameters)
            queries += record
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders?.let { wrap(record, it) })
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            val record = RecordedQuery(sql, parameters)
            queries += record
            return delegate.execute(identifier, sql, parameters, binders?.let { wrap(record, it) })
        }

        private fun wrap(
            record: RecordedQuery,
            binders: SqlPreparedStatement.() -> Unit,
        ): SqlPreparedStatement.() -> Unit = {
            val statement = this
            binders.invoke(
                object : SqlPreparedStatement {
                    override fun bindBytes(index: Int, bytes: ByteArray?) {
                        record.bindings[index] = bytes
                        statement.bindBytes(index, bytes)
                    }

                    override fun bindLong(index: Int, long: Long?) {
                        record.bindings[index] = long
                        statement.bindLong(index, long)
                    }

                    override fun bindDouble(index: Int, double: Double?) {
                        record.bindings[index] = double
                        statement.bindDouble(index, double)
                    }

                    override fun bindString(index: Int, string: String?) {
                        record.bindings[index] = string
                        statement.bindString(index, string)
                    }

                    override fun bindBoolean(index: Int, boolean: Boolean?) {
                        record.bindings[index] = boolean
                        statement.bindBoolean(index, boolean)
                    }
                },
            )
        }
    }

    private fun chapter(mangaId: Long, url: String, lastModifiedAt: Long) = Chapter.create().copy(
        mangaId = mangaId,
        url = url,
        name = url,
        dateFetch = Instant.fromEpochMilliseconds(1_000),
        lastModifiedAt = lastModifiedAt,
    )

    private suspend fun newDriver(): SqlDriver =
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { Database.Schema.create(it).await() }

    private suspend fun SqlDriver.insertManga(
        id: Long,
        sourceId: Long,
        url: String,
        lastModifiedAt: Long,
    ) {
        execute(
            null,
            """
            INSERT INTO manga(
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
                remote_memo, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized, remote_cover,
                state_cover_last_modified, last_modified_at, version, is_syncing,
                user_favorite_at, favorite_modified_at, remote_alt_titles, remote_external_links,
                remote_extra_info, remote_trackers, remote_stats) VALUES (
                $id, $sourceId, '$url', 'Title', 0, 0,
                '{}', '', 0, 0,
                0, 1, NULL,
                123, $lastModifiedAt, 1, 0,
                1000, 500, '[]', '[]', '[]', '{}', '{}')
            """.trimIndent(),
            0,
        ).await()
    }
}
