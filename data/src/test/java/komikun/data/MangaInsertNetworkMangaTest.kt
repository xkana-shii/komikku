package komikun.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.domain.manga.model.Manga

class MangaInsertNetworkMangaTest {

    @Test
    fun `an existing non hitomi row with updateInfo false is returned without executing the upsert`(): Unit =
        runBlocking {
            val fixture = Fixture()
            try {
                val stored = fixture.repository.insertNetworkManga(
                    listOf(manga(OTHER_SOURCE, "/manga/existing", "Original")),
                    updateInfo = true,
                ).single()
                fixture.recorder.clear()

                val result = fixture.repository.insertNetworkManga(
                    listOf(manga(OTHER_SOURCE, "/manga/existing", "Changed")),
                    updateInfo = false,
                ).single()

                result shouldBe stored
                fixture.repository.getMangaByUrlAndSourceId("/manga/existing", OTHER_SOURCE) shouldBe stored
                fixture.recorder.writes() shouldBe emptyList()
                fixture.recorder.notifications.none { it == "manga" } shouldBe true
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `an existing hitomi row with updateInfo false is returned without executing the upsert`(): Unit =
        runBlocking {
            val fixture = Fixture()
            try {
                val stored = fixture.repository.insertNetworkManga(
                    listOf(manga(HITOMI_SOURCE, "/manga/slug-777.html", "Original")),
                    updateInfo = true,
                ).single()
                fixture.recorder.clear()

                val result = fixture.repository.insertNetworkManga(
                    listOf(manga(HITOMI_SOURCE, "/doujinshi/other-slug-777.html", "Changed")),
                    updateInfo = false,
                ).single()

                result shouldBe stored
                result.url shouldBe canonical(777)
                fixture.repository.getMangaByUrlAndSourceId(canonical(777), HITOMI_SOURCE) shouldBe stored
                fixture.recorder.writes() shouldBe emptyList()
                fixture.recorder.notifications.none { it == "manga" } shouldBe true
            } finally {
                fixture.close()
            }
        }

    @Test
    fun `updateInfo false skips existing rows and inserts missing rows in input order`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            val existingRegular = fixture.repository.insertNetworkManga(
                listOf(manga(OTHER_SOURCE, "/manga/existing", "Stored regular")),
                updateInfo = true,
            ).single()
            val existingHitomi = fixture.repository.insertNetworkManga(
                listOf(manga(HITOMI_SOURCE, "/manga/slug-1000.html", "Stored hitomi")),
                updateInfo = true,
            ).single()
            fixture.recorder.clear()

            val results = fixture.repository.insertNetworkManga(
                listOf(
                    manga(OTHER_SOURCE, "/manga/existing", "Changed regular"),
                    manga(OTHER_SOURCE, "/manga/missing", "Missing regular"),
                    manga(HITOMI_SOURCE, "/doujinshi/legacy-slug-1000.html", "Changed hitomi"),
                    manga(HitomiIdentity.OLD_SOURCE_ID, "/manga/missing-hitomi-1001.html", "Missing hitomi"),
                ),
                updateInfo = false,
            )

            results.size shouldBe 4
            results[0] shouldBe existingRegular
            results[1].source shouldBe OTHER_SOURCE
            results[1].url shouldBe "/manga/missing"
            results[1].ogTitle shouldBe "Missing regular"
            results[2] shouldBe existingHitomi
            results[3].source shouldBe HITOMI_SOURCE
            results[3].url shouldBe canonical(1001)
            results[3].ogTitle shouldBe "Missing hitomi"
            fixture.repository.getAll().size shouldBe 4
            fixture.recorder.inserts().size shouldBe 2
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `duplicate keys with updateInfo false insert once and return the same stored row`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            val first = manga(OTHER_SOURCE, "/manga/duplicate", "First")
            val second = manga(OTHER_SOURCE, "/manga/duplicate", "Second")

            val results = fixture.repository.insertNetworkManga(listOf(first, second), updateInfo = false)

            val stored = fixture.repository.getMangaByUrlAndSourceId("/manga/duplicate", OTHER_SOURCE)!!
            stored.ogTitle shouldBe "First"
            results shouldBe listOf(stored, stored)
            fixture.recorder.inserts().size shouldBe 1
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `updateInfo true still updates an existing non library row`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            val stored = fixture.repository.insertNetworkManga(
                listOf(manga(OTHER_SOURCE, "/manga/update", "Old")),
                updateInfo = true,
            ).single()
            fixture.recorder.clear()

            val updated = fixture.repository.insertNetworkManga(
                listOf(manga(OTHER_SOURCE, "/manga/update", "New")),
                updateInfo = true,
            ).single()

            updated.id shouldBe stored.id
            updated.ogTitle shouldBe "New"
            fixture.repository.getMangaByUrlAndSourceId("/manga/update", OTHER_SOURCE)?.ogTitle shouldBe "New"
            fixture.recorder.inserts().size shouldBe 1
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a promoted legacy hitomi alias is not skipped with updateInfo false and is returned normalized`(): Unit =
        runBlocking {
            val fixture = Fixture()
            try {
                fixture.insertRawLegacyManga(
                    id = 500L,
                    sourceId = HitomiIdentity.OLD_SOURCE_ID,
                    url = "/doujinshi/legacy-900.html",
                    title = "Legacy legacy url",
                )
                fixture.insertRawLegacyManga(
                    id = 600L,
                    sourceId = HitomiIdentity.OLD_SOURCE_ID,
                    url = canonical(901),
                    title = "Legacy canonical url",
                )
                fixture.recorder.clear()

                val results = fixture.repository.insertNetworkManga(
                    listOf(
                        manga(HITOMI_SOURCE, "/manga/slug-900.html", "Incoming 900"),
                        manga(HITOMI_SOURCE, canonical(901), "Incoming 901"),
                    ),
                    updateInfo = false,
                )

                results.size shouldBe 2
                results[0].id shouldBe 500L
                results[0].source shouldBe HITOMI_SOURCE
                results[0].url shouldBe canonical(900)
                results[0].ogTitle shouldBe "Legacy legacy url"
                results[1].id shouldBe 600L
                results[1].source shouldBe HITOMI_SOURCE
                results[1].url shouldBe canonical(901)
                results[1].ogTitle shouldBe "Legacy canonical url"
                fixture.repository.getAll().sortedBy { it.id } shouldBe results
                fixture.recorder.writes().count { it.contains("UPDATE manga") } shouldBe 2
                fixture.recorder.inserts().size shouldBe 2
            } finally {
                fixture.close()
            }
        }

    private fun manga(source: Long, url: String, title: String): Manga = Manga.create().copy(
        source = source,
        url = url,
        ogTitle = title,
        initialized = true,
    )

    private fun canonical(id: Long): String = "https://hitomi.la/galleries/$id.html"

    private class Fixture {
        private val rawDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val recorder = RecordingSqlDriver(rawDriver)
        val repository: MangaRepositoryImpl

        init {
            runBlocking {
                Database.Schema.create(rawDriver).await()
            }
            repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(recorder))
        }

        fun close() = rawDriver.close()

        suspend fun insertRawLegacyManga(id: Long, sourceId: Long, url: String, title: String) {
            recorder.execute(
                null,
                """
                INSERT INTO manga(
                    id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
                    remote_memo, user_notes, user_reader_flags, user_chapter_flags,
                    state_chapter_fetch_interval, state_initialized, remote_cover,
                    state_cover_last_modified, last_modified_at, version, is_syncing,
                    user_favorite_at, favorite_modified_at, remote_alt_titles, remote_external_links,
                    remote_extra_info, remote_trackers, remote_stats) VALUES (
                    $id, $sourceId, '$url', '$title', 0, 0,
                    '{}', '', 0, 0,
                    0, 1, NULL,
                    123, 10, 1, 0,
                    NULL, NULL, '[]', '[]', '[]', '{}', '{}')
                """.trimIndent(),
                0,
            ).await()
        }
    }

    private class RecordingSqlDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        val statements = mutableListOf<String>()
        val notifications = mutableListOf<String>()

        fun clear() {
            statements.clear()
            notifications.clear()
        }

        fun writes(): List<String> = statements.filter { WRITE.containsMatchIn(it) }

        fun inserts(): List<String> = statements.filter { INSERT_MANGA.containsMatchIn(it) }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            statements += sql
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            statements += sql
            return delegate.execute(identifier, sql, parameters, binders)
        }

        override fun notifyListeners(vararg queryKeys: String) {
            notifications += queryKeys
            delegate.notifyListeners(*queryKeys)
        }

        private companion object {
            val WRITE = Regex("""^\s*(INSERT|UPDATE|DELETE)\b""", RegexOption.IGNORE_CASE)
            val INSERT_MANGA = Regex("""^\s*INSERT\s+INTO\s+manga\b""", RegexOption.IGNORE_CASE)
        }
    }

    private companion object {
        const val OTHER_SOURCE = 1L
        val HITOMI_SOURCE = HitomiIdentity.SOURCE_IDS.first()
    }
}
