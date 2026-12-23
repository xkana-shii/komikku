// KUN -->
package tachiyomi.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test
import tachiyomi.data.backup.RestoreRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.backup.model.RestoredHistory
import tachiyomi.domain.backup.model.RestoredManga
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.toMangaUpdate
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The Hitomi identity rules of the history tombstone queue: a legacy Hitomi removal queues both
 * its raw row and its canonical alias with the same removal time, a canonical row queues only
 * its own, a re-read cancels both aliases, and the alias-aware count query sees either.
 */
class HistoryHitomiTombstoneQueueTest {

    private val delegated = HitomiIdentity.SOURCE_IDS.first()
    private val canonicalUrl = "https://hitomi.la/galleries/123.html"

    @Test
    fun `a legacy hitomi removal queues raw and canonical rows with the same time`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            fixture.insertManga(id = 1L, sourceId = HitomiIdentity.OLD_SOURCE_ID, url = "/doujinshi/slug-123.html")
            fixture.insertChapter(mangaId = 1L, chapterId = 11L, url = "/m/ch1")
            fixture.insertHistory(mangaId = 1L, chapterId = 11L, historyId = 101L, readAt = 5_000L)

            val before = Clock.System.now().toEpochMilliseconds()
            fixture.repository.removeHistory(queueForSync = true, historyIds = listOf(101L))
            val after = Clock.System.now().toEpochMilliseconds()

            val pending = fixture.repository.getPendingHistoryDeletions(limit = 10)
            pending.size shouldBe 2
            pending.map { Triple(it.sourceId, it.mangaUrl, it.chapterUrl) }.toSet() shouldBe setOf(
                Triple(HitomiIdentity.OLD_SOURCE_ID, "/doujinshi/slug-123.html", "/m/ch1"),
                Triple(delegated, canonicalUrl, "/m/ch1"),
            )
            // Both rows carry the exact same removal time, within the call's window.
            val times = pending.map { it.removedAtMs }.toSet()
            times.size shouldBe 1
            val removedAtMs = times.single()
            (removedAtMs in before..after) shouldBe true
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a canonical hitomi removal queues only the canonical row`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            fixture.insertManga(id = 1L, sourceId = delegated, url = canonicalUrl)
            fixture.insertChapter(mangaId = 1L, chapterId = 11L, url = "/m/ch1")
            fixture.insertHistory(mangaId = 1L, chapterId = 11L, historyId = 101L, readAt = 5_000L)

            fixture.repository.removeHistory(queueForSync = true, historyIds = listOf(101L))

            fixture.repository.getPendingHistoryDeletions(limit = 10)
                .map { Triple(it.sourceId, it.mangaUrl, it.chapterUrl) } shouldBe
                listOf(Triple(delegated, canonicalUrl, "/m/ch1"))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a non-hitomi removal still queues exactly one raw row`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            fixture.insertManga(id = 1L, sourceId = 7L, url = "/m")
            fixture.insertChapter(mangaId = 1L, chapterId = 11L, url = "/m/ch1")
            fixture.insertHistory(mangaId = 1L, chapterId = 11L, historyId = 101L, readAt = 5_000L)

            fixture.repository.removeHistory(queueForSync = true, historyIds = listOf(101L))

            fixture.repository.getPendingHistoryDeletions(limit = 10)
                .map { Triple(it.sourceId, it.mangaUrl, it.chapterUrl) } shouldBe
                listOf(Triple(7L, "/m", "/m/ch1"))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a re-read cancels both raw and canonical queued rows`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            fixture.insertManga(id = 1L, sourceId = HitomiIdentity.OLD_SOURCE_ID, url = "/doujinshi/slug-123.html")
            fixture.insertChapter(mangaId = 1L, chapterId = 11L, url = "/m/ch1")
            fixture.insertHistory(mangaId = 1L, chapterId = 11L, historyId = 101L, readAt = 5_000L)
            fixture.repository.removeHistory(queueForSync = true, historyIds = listOf(101L))
            fixture.repository.getPendingHistoryDeletions(limit = 10).size shouldBe 2

            fixture.repository.upsertHistory(
                HistoryUpdate(
                    chapterId = 11L,
                    readAt = Instant.fromEpochMilliseconds(9_000L),
                    sessionReadDuration = 30L,
                ),
            )

            // A live read supersedes both queued identities, not only the raw one.
            fixture.repository.getPendingHistoryDeletions(limit = 10).shouldBeEmpty()
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a canonical local chapter read cancels a preserved legacy pending history row`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            // The repair canonicalised the manga row and preserved the legacy timestamped pending row.
            fixture.insertManga(id = 1L, sourceId = delegated, url = canonicalUrl)
            fixture.insertChapter(mangaId = 1L, chapterId = 11L, url = "/m/ch1")
            fixture.insertHistory(mangaId = 1L, chapterId = 11L, historyId = 101L, readAt = null)
            fixture.insertPendingHistoryDeletion(
                sourceId = HitomiIdentity.OLD_SOURCE_ID,
                mangaUrl = "/doujinshi/slug-123.html",
                chapterUrl = "/m/ch1",
                removedAtMs = 1_700_000_000_000L,
            )

            fixture.repository.upsertHistory(
                HistoryUpdate(
                    chapterId = 11L,
                    readAt = Instant.fromEpochMilliseconds(9_000L),
                    sessionReadDuration = 30L,
                ),
            )

            fixture.repository.getPendingHistoryDeletions(limit = 10).shouldBeEmpty()
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a legacy pending history row blocks a restore write to a canonical local chapter`(): Unit = runBlocking {
        val fixture = Fixture()
        try {
            fixture.insertManga(id = 1L, sourceId = delegated, url = canonicalUrl)
            fixture.insertChapter(mangaId = 1L, chapterId = 11L, url = "/m/ch1")
            fixture.insertChapter(mangaId = 1L, chapterId = 12L, url = "/m/ch2")
            fixture.insertHistory(mangaId = 1L, chapterId = 11L, historyId = 101L, readAt = 5_000L)
            // Both chapters keep a legacy pending-removal alias under the old in-app Hitomi id.
            fixture.insertPendingHistoryDeletion(
                sourceId = HitomiIdentity.OLD_SOURCE_ID,
                mangaUrl = "/doujinshi/slug-123.html",
                chapterUrl = "/m/ch1",
                removedAtMs = 1_700_000_000_000L,
            )
            fixture.insertPendingHistoryDeletion(
                sourceId = HitomiIdentity.OLD_SOURCE_ID,
                mangaUrl = "/doujinshi/slug-123.html",
                chapterUrl = "/m/ch2",
                removedAtMs = 1_700_000_000_000L,
            )

            fixture.restoreRepository().restoreManga(
                entries = listOf(
                    RestoredManga(
                        manga = Manga.create().copy(
                            id = 1L,
                            source = delegated,
                            url = canonicalUrl,
                            ogTitle = "Title",
                            favorite = true,
                            dateAdded = Instant.fromEpochMilliseconds(1_000L),
                            updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
                            initialized = true,
                            lastModifiedAt = 50L,
                            favoriteModifiedAt = 500L,
                            version = 5L,
                            notes = "",
                            memo = JsonObject(emptyMap()),
                        ),
                        chapters = emptyList(),
                        categoryIds = null,
                        history = listOf(
                            RestoredHistory("/m/ch1", Instant.fromEpochMilliseconds(9_000L), 30L),
                            RestoredHistory("/m/ch2", Instant.fromEpochMilliseconds(9_000L), 30L),
                        ),
                        tracks = emptyList(),
                        excludedScanlators = emptyList(),
                    ),
                ),
                isSync = false,
                restoreCategories = false,
                restoreTracking = false,
                restoreHistory = true,
                restoreCustomInfo = false,
                removeMissingChaptersBefore = null,
                update = { it.toMangaUpdate() },
            )

            // The existing row is not overwritten and the absent row is not inserted.
            val history = fixture.repository.getHistoryByMangaId(1L)
            history.map { it.chapterId } shouldBe listOf(11L)
            history.single().readAt?.toEpochMilliseconds() shouldBe 5_000L
        } finally {
            fixture.close()
        }
    }

    private class Fixture {
        private val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val database = DatabaseBindings.providesDatabase(driver)
        val repository = HistoryRepositoryImpl(database)

        init {
            runBlocking {
                driver.execute(null, "PRAGMA foreign_keys = ON", 0).await()
                Database.Schema.create(driver).await()
            }
        }

        fun close() = driver.close()

        fun restoreRepository() = RestoreRepositoryImpl(
            database = database,
            mangaRepository = MangaRepositoryImpl(database),
            chapterRepository = ChapterRepositoryImpl(database),
            trackRepository = TrackRepositoryImpl(database),
        )

        suspend fun insertManga(id: Long, sourceId: Long, url: String) {
            driver.execute(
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
            driver.execute(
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
            driver.execute(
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
            removedAtMs: Long,
        ) {
            driver.execute(
                null,
                "INSERT INTO pending_history_deletion(source_id, manga_url, chapter_url, removed_at_ms) " +
                    "VALUES ($sourceId, '$mangaUrl', '$chapterUrl', $removedAtMs)",
                0,
            ).await()
        }
    }
}
// KUN <--
