// KUN -->
package tachiyomi.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import exh.metadata.metadata.syMetadata
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import tachiyomi.data.backup.RestoreRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.backup.model.RestoredManga
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.toMangaUpdate
import kotlin.time.Instant

/**
 * Guards the ported SY-metadata-in-the-memo behaviour on the restore path.
 *
 * The pre-port restore wrote SY metadata through `restoreFlatMetadata`, which never overwrote an
 * existing entry. The port copies `memo` wholesale from the winning row, so a winning payload that
 * carries no `tachiyomi.sy.metadata` must not wipe the local metadata — and a sync restore must put
 * the `is_syncing` flags back to 0, or the triggers skip every later local edit.
 */
class RestoreRepositoryMemoMetadataTest {

    @Test
    fun `a winning incoming row without SY metadata keeps the local memo metadata`() {
        runBlocking {
            // The winner's own memo keys come through; the local `other` key goes with the memo it
            // belonged to; the local SY object is carried over.
            val restored = restoreAndLoad(localMemo = LOCAL_MEMO, incomingMemo = WINNER_MEMO)

            restored.memo shouldBe json(WINNER_MEMO_WITH_LOCAL_SY_METADATA)
            restored.memo.syMetadata()!!.json shouldBe
                json(LOCAL_MEMO).syMetadata()!!.json
        }
    }

    @Test
    fun `a winning incoming row with SY metadata replaces the local one`() {
        runBlocking {
            val restored = restoreAndLoad(localMemo = LOCAL_MEMO, incomingMemo = INCOMING_SY_MEMO)

            // No merge with the local object: the sender's metadata is authoritative when present.
            restored.memo shouldBe json(INCOMING_SY_MEMO)
        }
    }

    @Test
    fun `an older incoming row keeps the whole local memo`() {
        runBlocking {
            val restored = restoreAndLoad(
                localMemo = LOCAL_MEMO,
                incomingMemo = INCOMING_SY_MEMO,
                incomingVersion = 1L,
                incomingLastModifiedAt = 5L,
            )

            restored.memo shouldBe json(LOCAL_MEMO)
        }
    }

    @Test
    fun `a legacy 601 section is folded when the entry is new`() {
        runBlocking {
            // No local row: nothing exists to protect, so the 601 section fills the empty memo.
            val restored = restoreAndLoad(
                localMemo = "{}",
                incomingMemo = "{}",
                legacyFlatMetadata = json(LEGACY_METADATA),
                insertLocal = false,
            )

            restored.memo.syMetadata()!!.json shouldBe json(LEGACY_METADATA)
        }
    }

    @Test
    fun `a legacy 601 section does not overwrite the local memo metadata`() {
        runBlocking {
            // The winner carries no metadata, the local row does, and a stale 601 section is also
            // present: the local metadata wins over the 601 section (precedence), and the winner's
            // own keys still come through.
            val restored = restoreAndLoad(
                localMemo = LOCAL_MEMO,
                incomingMemo = WINNER_MEMO,
                legacyFlatMetadata = json(LEGACY_METADATA),
            )

            restored.memo shouldBe json(WINNER_MEMO_WITH_LOCAL_SY_METADATA)
            restored.memo.syMetadata()!!.json shouldBe json(LOCAL_MEMO).syMetadata()!!.json
        }
    }

    @Test
    fun `a legacy 601 section is folded when a local entry has no metadata`() {
        runBlocking {
            // Neither side has memo metadata, so the 601 section is the only source and fills it.
            val restored = restoreAndLoad(
                localMemo = "{}",
                incomingMemo = "{}",
                legacyFlatMetadata = json(LEGACY_METADATA),
            )

            restored.memo.syMetadata()!!.json shouldBe json(LEGACY_METADATA)
        }
    }

    @Test
    fun `a sync restore clears is_syncing on restored manga and chapters`() {
        runBlocking {
            val driver = newDriver()
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val mangaRepository = MangaRepositoryImpl(database)
                val chapterRepository = ChapterRepositoryImpl(database)
                val repository = RestoreRepositoryImpl(
                    database = database,
                    mangaRepository = mangaRepository,
                    chapterRepository = chapterRepository,
                    trackRepository = TrackRepositoryImpl(database),
                )

                driver.insertManga(LOCAL_MEMO)
                chapterRepository.addAll(listOf(chapter("/c1")))
                // What SyncManager leaves behind before it hands the delta to the restore: the rows
                // still carry the upload flag.
                driver.execute(null, "UPDATE manga SET is_syncing = 1 WHERE id = 1", 0).await()
                driver.execute(null, "UPDATE chapter SET is_syncing = 1 WHERE id = 1", 0).await()

                // Records every row write's resulting flag, so the assertion below can prove the
                // restore actually wrote with the flag set, not just that the end state happens to be 0.
                driver.execute(
                    null,
                    "CREATE TABLE manga_syncing_log(value INTEGER NOT NULL)",
                    0,
                ).await()
                driver.execute(
                    null,
                    "CREATE TRIGGER log_manga_syncing AFTER UPDATE ON manga " +
                        "BEGIN INSERT INTO manga_syncing_log VALUES (new.is_syncing); END",
                    0,
                ).await()
                driver.execute(
                    null,
                    "CREATE TABLE chapter_syncing_log(value INTEGER NOT NULL)",
                    0,
                ).await()
                driver.execute(
                    null,
                    "CREATE TRIGGER log_chapter_syncing AFTER UPDATE ON chapter " +
                        "BEGIN INSERT INTO chapter_syncing_log VALUES (new.is_syncing); END",
                    0,
                ).await()

                repository.restoreManga(
                    entries = listOf(
                        RestoredManga(
                            manga = incoming(memo = LOCAL_MEMO, version = 2L, lastModifiedAt = 20L),
                            chapters = emptyList(),
                            categoryIds = null,
                            history = emptyList(),
                            tracks = emptyList(),
                            excludedScanlators = emptyList(),
                        ),
                    ),
                    isSync = true,
                    restoreCategories = false,
                    // Not a complete-list restore, so the seeded chapter is left alone.
                    removeMissingChaptersBefore = null,
                    update = { it.toMangaUpdate() },
                )

                // Every write before the last one carried the syncing flag...
                driver.syncingLog("manga_syncing_log").let { log ->
                    log.first() shouldBe 1L
                    log.dropLast(1).all { it == 1L } shouldBe true
                    // ...and the final write is the reset that puts the rows back to "user edit
                    // stamps again".
                    log.last() shouldBe 0L
                }
                // The reset itself is the only chapter write, and it clears the flag too.
                driver.syncingLog("chapter_syncing_log") shouldBe listOf(0L)

                driver.scalarLong("SELECT is_syncing FROM manga WHERE id = 1") shouldBe 0L
                driver.scalarLong("SELECT is_syncing FROM chapter WHERE id = 1") shouldBe 0L
                // The reset is not a user edit: the trigger's guards keep it from stamping "now".
                driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 1") shouldBe 20L
                driver.scalarLong("SELECT last_modified_at FROM chapter WHERE id = 1") shouldBe 500L
            } finally {
                driver.close()
            }
        }
    }

    private suspend fun restoreAndLoad(
        localMemo: String,
        incomingMemo: String,
        incomingVersion: Long = 2L,
        incomingLastModifiedAt: Long = 20L,
        legacyFlatMetadata: JsonObject? = null,
        insertLocal: Boolean = true,
    ): Manga {
        val driver = newDriver()
        return try {
            val database = DatabaseBindings.providesDatabase(driver)
            val mangaRepository = MangaRepositoryImpl(database)
            val repository = RestoreRepositoryImpl(
                database = database,
                mangaRepository = mangaRepository,
                chapterRepository = ChapterRepositoryImpl(database),
                trackRepository = TrackRepositoryImpl(database),
            )

            if (insertLocal) driver.insertManga(localMemo)
            repository.restoreManga(
                entries = listOf(
                    RestoredManga(
                        manga = incoming(
                            memo = incomingMemo,
                            version = incomingVersion,
                            lastModifiedAt = incomingLastModifiedAt,
                        ),
                        chapters = emptyList(),
                        categoryIds = null,
                        history = emptyList(),
                        tracks = emptyList(),
                        excludedScanlators = emptyList(),
                        legacyFlatMetadata = legacyFlatMetadata,
                    ),
                ),
                isSync = true,
                restoreCategories = false,
                removeMissingChaptersBefore = null,
                update = { it.toMangaUpdate() },
            )

            mangaRepository.getMangaByUrlAndSourceId("/manga/1", 1)!!
        } finally {
            driver.close()
        }
    }

    private fun incoming(memo: String, version: Long, lastModifiedAt: Long) = Manga.create().copy(
        id = 1L,
        source = 1L,
        favorite = true,
        dateAdded = Instant.fromEpochMilliseconds(1_000),
        url = "/manga/1",
        ogTitle = "Title",
        ogGenre = listOf("Drama"),
        ogStatus = 0L,
        updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
        initialized = true,
        lastModifiedAt = lastModifiedAt,
        favoriteModifiedAt = 500L,
        version = version,
        notes = "",
        memo = json(memo),
    )

    private fun chapter(url: String) = Chapter.create().copy(
        mangaId = 1L,
        url = url,
        name = url,
        version = 1L,
        dateFetch = Instant.fromEpochMilliseconds(1_000),
        lastModifiedAt = 500L,
    )

    private fun json(value: String): JsonObject = Json.parseToJsonElement(value).jsonObject

    private suspend fun newDriver(): SqlDriver {
        return JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also {
            Database.Schema.create(it).await()
        }
    }

    private fun SqlDriver.syncingLog(table: String): List<Long> = executeQuery(
        null,
        "SELECT value FROM $table ORDER BY rowid",
        { cursor ->
            val values = mutableListOf<Long>()
            while (cursor.next().value) values += cursor.getLong(0)!!
            QueryResult.Value<List<Long>>(values.toList())
        },
        0,
    ).value

    private fun SqlDriver.scalarLong(sql: String): Long? = executeQuery(
        null,
        sql,
        { cursor ->
            cursor.next()
            QueryResult.Value(cursor.getLong(0))
        },
        0,
    ).value

    private suspend fun SqlDriver.insertManga(memo: String) {
        execute(
            null,
            """
            INSERT INTO manga(
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
                remote_memo, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized, remote_cover,
                state_cover_last_modified, last_modified_at, version, is_syncing,
                user_favorite_at, favorite_modified_at, remote_alt_titles, remote_external_links, remote_extra_info, remote_trackers, remote_stats) VALUES (
                1, 1, '/manga/1', 'Title', 0, 0,
                CAST('$memo' AS BLOB), '', 0, 0,
                0, 1, 'https://example.com/cover.jpg',
                123, 10, 1, 0,
                1000, 500, '[]', '[]', '[]', '{}', '{}')
            """.trimIndent(),
            0,
        ).await()
    }

    private companion object {
        const val LOCAL_MEMO =
            """{"other":"kept","tachiyomi.sy.metadata":{"uploader":"u","tags":[{"namespace":"ns","name":"tag","type":1}],"titles":[{"title":"Alt","type":1}]}}"""
        const val WINNER_MEMO = """{"winner":"w"}"""
        const val WINNER_MEMO_WITH_LOCAL_SY_METADATA =
            """{"winner":"w","tachiyomi.sy.metadata":{"uploader":"u","tags":[{"namespace":"ns","name":"tag","type":1}],"titles":[{"title":"Alt","type":1}]}}"""
        const val INCOMING_SY_MEMO =
            """{"tachiyomi.sy.metadata":{"uploader":"incoming","tags":[],"titles":[]}}"""
        const val LEGACY_METADATA = """{"uploader":"legacy","gId":"from-601","version":1,"tags":[],"titles":[]}"""
    }
}
// KUN <--
