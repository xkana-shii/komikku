// KUN -->
package tachiyomi.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import exh.source.MERGED_SOURCE_ID
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test
import tachiyomi.data.backup.RestoreRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.manga.MergedMangaMapper
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.backup.model.RestoredManga
import tachiyomi.domain.backup.model.RestoredMergeSettings
import tachiyomi.domain.backup.model.RestoredMergedEntry
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergeSettings
import tachiyomi.domain.manga.model.MergedEntry
import tachiyomi.domain.manga.model.toMangaUpdate
import kotlin.time.Instant

/**
 * Hitomi URL normalization at the restore boundary: legacy gallery URLs and the old in-app source
 * id must land on the canonical row instead of inserting a duplicate, and the restored row must end
 * canonical. Non-Hitomi sources keep their exact URL form.
 */
class RestoreRepositoryHitomiUrlTest {

    @Test
    fun `a canonical local favorite restored from a legacy url stays one canonical row`() {
        runBlocking {
            val driver = newDriver()
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = restoreRepository(database)
                driver.insertManga(id = 10L, sourceId = DELEGATED, url = CANONICAL_123, favorite = true)

                restoreEntry(
                    repository = repository,
                    manga = hitomiManga(
                        source = DELEGATED,
                        url = "/doujinshi/some-slug-123.html",
                        title = "Restored title",
                        version = 5L,
                        lastModifiedAt = 50L,
                    ),
                )

                driver.mangaRows() shouldBe listOf(Row(id = 10L, sourceId = DELEGATED, url = CANONICAL_123))
                driver.titleOf(10L) shouldBe "Restored title"
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `a legacy local row restored from a canonical or legacy url converges to canonical`() {
        runBlocking {
            val driver = newDriver()
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = restoreRepository(database)
                driver.insertManga(
                    id = 11L,
                    sourceId = DELEGATED,
                    url = "/doujinshi/old-slug-123.html",
                    favorite = true,
                )

                restoreEntry(
                    repository = repository,
                    manga = hitomiManga(
                        source = DELEGATED,
                        url = CANONICAL_123,
                        title = "Restored",
                        version = 5L,
                        lastModifiedAt = 50L,
                    ),
                )

                driver.mangaRows() shouldBe listOf(Row(id = 11L, sourceId = DELEGATED, url = CANONICAL_123))
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `a local row under the old hitomi id converges to the delegated source and canonical url`() {
        runBlocking {
            val driver = newDriver()
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = restoreRepository(database)
                driver.insertManga(
                    id = 12L,
                    sourceId = HitomiIdentity.OLD_SOURCE_ID,
                    url = "/manga/legacy-slug-123.html",
                    favorite = true,
                )

                restoreEntry(
                    repository = repository,
                    manga = hitomiManga(
                        source = DELEGATED,
                        url = "/imageset/other-slug-123.html",
                        title = "Restored",
                        version = 5L,
                        lastModifiedAt = 50L,
                    ),
                )

                driver.mangaRows() shouldBe listOf(Row(id = 12L, sourceId = DELEGATED, url = CANONICAL_123))
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `a different hitomi language source is a separate row, not a duplicate`() {
        runBlocking {
            val driver = newDriver()
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = restoreRepository(database)
                driver.insertManga(id = 13L, sourceId = DELEGATED, url = CANONICAL_123, favorite = true)

                restoreEntry(
                    repository = repository,
                    manga = hitomiManga(
                        source = ANOTHER_LANGUAGE,
                        url = "/doujinshi/slug-123.html",
                        title = "Other language",
                        version = 5L,
                        lastModifiedAt = 50L,
                    ),
                )

                driver.mangaRows() shouldBe listOf(
                    Row(id = 13L, sourceId = DELEGATED, url = CANONICAL_123),
                    Row(id = 14L, sourceId = ANOTHER_LANGUAGE, url = CANONICAL_123),
                )
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `legacy hitomi merge references and settings resolve canonical local children`() {
        runBlocking {
            val driver = newDriver()
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = restoreRepository(database)
                driver.insertManga(id = 1L, sourceId = MERGED_SOURCE, url = "/merge", version = 5L)
                driver.insertManga(id = 2L, sourceId = DELEGATED, url = CANONICAL_123)
                driver.insertManga(id = 3L, sourceId = DELEGATED, url = CANONICAL_456)
                driver.insertMerge(mergeId = 1L)

                restoreEntry(
                    repository = repository,
                    manga = mergedManga(version = 5L, lastModifiedAt = 10L),
                    mergedEntries = listOf(
                        RestoredMergedEntry(
                            mangaUrl = "/doujinshi/legacy-slug-123.html",
                            mangaSourceId = HitomiIdentity.OLD_SOURCE_ID,
                            fetchChapterUpdates = true,
                            downloadChapters = false,
                            chapterPriority = 3,
                        ),
                    ),
                    mergeSettings = RestoredMergeSettings(
                        chapterSortMode = MergeSettings.CHAPTER_SORT_PRIORITY,
                        infoMangaUrl = "/manga/legacy-slug-456.html",
                        infoMangaSourceId = HitomiIdentity.OLD_SOURCE_ID,
                        copyReadState = false,
                    ),
                )

                entries(database, mergeId = 1L).map { it.mangaId } shouldBe listOf(2L)
                entries(database, mergeId = 1L).single().chapterPriority shouldBe 3
                settings(database, mergeId = 1L).run {
                    chapterSortMode shouldBe MergeSettings.CHAPTER_SORT_PRIORITY
                    infoMangaId shouldBe 3L
                }
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `parsed urls canonicalize hitomi rows for the matcher and leave other sources exact`() {
        runBlocking {
            val driver = newDriver()
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = restoreRepository(database)
                driver.insertManga(id = 20L, sourceId = DELEGATED, url = CANONICAL_123)
                driver.insertManga(id = 21L, sourceId = DELEGATED, url = "/doujinshi/slug-123.html")
                driver.insertManga(id = 22L, sourceId = 42L, url = "/doujinshi/slug-123.html")

                repository.getMangaUrlsBySourceId() shouldBe mapOf(
                    DELEGATED to setOf(CANONICAL_123),
                    42L to setOf("/doujinshi/slug-123.html"),
                )
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `non-hitomi restore keeps its exact url identity`() {
        runBlocking {
            val driver = newDriver()
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = restoreRepository(database)
                driver.insertManga(id = 30L, sourceId = 42L, url = "/doujinshi/slug-123.html", favorite = true)

                restoreEntry(
                    repository = repository,
                    manga = Manga.create().copy(
                        id = 30L,
                        source = 42L,
                        favorite = true,
                        dateAdded = Instant.fromEpochMilliseconds(1_000),
                        url = "/doujinshi/slug-123.html",
                        ogTitle = "Exact",
                        updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
                        initialized = true,
                        lastModifiedAt = 50L,
                        favoriteModifiedAt = 500L,
                        version = 5L,
                        notes = "",
                        memo = JsonObject(emptyMap()),
                    ),
                )

                driver.mangaRows() shouldBe listOf(
                    Row(id = 30L, sourceId = 42L, url = "/doujinshi/slug-123.html"),
                )
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `a canonical local row under the old hitomi id converges without a duplicate`() {
        runBlocking {
            val driver = newDriver()
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = restoreRepository(database)
                driver.insertManga(
                    id = 15L,
                    sourceId = HitomiIdentity.OLD_SOURCE_ID,
                    url = CANONICAL_123,
                    favorite = true,
                )
                driver.insertManga(
                    id = 16L,
                    sourceId = HitomiIdentity.OLD_SOURCE_ID,
                    url = CANONICAL_456,
                    favorite = true,
                )

                restoreEntry(
                    repository = repository,
                    manga = hitomiManga(
                        source = DELEGATED,
                        url = "/doujinshi/legacy-slug-123.html",
                        title = "Restored 123",
                        version = 5L,
                        lastModifiedAt = 50L,
                    ),
                )
                restoreEntry(
                    repository = repository,
                    manga = hitomiManga(
                        source = HitomiIdentity.OLD_SOURCE_ID,
                        url = CANONICAL_456,
                        title = "Restored 456",
                        version = 5L,
                        lastModifiedAt = 50L,
                    ),
                )

                driver.mangaRows() shouldBe listOf(
                    Row(id = 15L, sourceId = DELEGATED, url = CANONICAL_123),
                    Row(id = 16L, sourceId = DELEGATED, url = CANONICAL_456),
                )
                driver.titleOf(15L) shouldBe "Restored 123"
                driver.titleOf(16L) shouldBe "Restored 456"
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `digit leading and html less legacy local rows converge to canonical without duplicates`() {
        runBlocking {
            val driver = newDriver()
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = restoreRepository(database)
                driver.insertManga(
                    id = 17L,
                    sourceId = DELEGATED,
                    url = "https://hitomi.la/galleries/2d-slug-123.html",
                    favorite = true,
                )
                driver.insertManga(
                    id = 18L,
                    sourceId = DELEGATED,
                    url = "/manga/slug-456",
                    favorite = true,
                )

                restoreEntry(
                    repository = repository,
                    manga = hitomiManga(
                        source = DELEGATED,
                        url = CANONICAL_123,
                        title = "Restored 123",
                        version = 5L,
                        lastModifiedAt = 50L,
                    ),
                )
                restoreEntry(
                    repository = repository,
                    manga = hitomiManga(
                        source = DELEGATED,
                        url = "/doujinshi/listing-slug-456.html",
                        title = "Restored 456",
                        version = 5L,
                        lastModifiedAt = 50L,
                    ),
                )

                driver.mangaRows() shouldBe listOf(
                    Row(id = 17L, sourceId = DELEGATED, url = CANONICAL_123),
                    Row(id = 18L, sourceId = DELEGATED, url = CANONICAL_456),
                )
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `restoring over coexisting canonical old id and delegated rows merges into the delegated row`() {
        runBlocking {
            val driver = newDriver()
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = restoreRepository(database)
                driver.insertManga(
                    id = 20L,
                    sourceId = DELEGATED,
                    url = CANONICAL_123,
                    favorite = false,
                )
                driver.insertManga(
                    id = 10L,
                    sourceId = HitomiIdentity.OLD_SOURCE_ID,
                    url = CANONICAL_123,
                    favorite = true,
                )
                driver.insertChapter(mangaId = 20L, chapterId = 120L)
                driver.insertChapter(mangaId = 10L, chapterId = 110L)

                restoreEntry(
                    repository = repository,
                    manga = hitomiManga(
                        source = DELEGATED,
                        url = "/doujinshi/legacy-slug-123.html",
                        title = "Restored",
                        version = 5L,
                        lastModifiedAt = 50L,
                    ).copy(favorite = false, favoriteModifiedAt = null),
                )

                // No UNIQUE(source_id, remote_url) failure, no new duplicate row: the target row is
                // updated in place and the old-id row stays intact with its chapter and favorite.
                driver.mangaRows() shouldBe listOf(
                    Row(id = 10L, sourceId = HitomiIdentity.OLD_SOURCE_ID, url = CANONICAL_123),
                    Row(id = 20L, sourceId = DELEGATED, url = CANONICAL_123),
                )
                driver.titleOf(20L) shouldBe "Restored"
                driver.favoriteOf(20L) shouldBe true
                driver.favoriteOf(10L) shouldBe true
                driver.scalarLong(
                    "SELECT count(*) FROM manga WHERE source_id = $DELEGATED AND remote_url = '$CANONICAL_123'",
                ) shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM chapter WHERE manga_id = 10") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM chapter WHERE manga_id = 20") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM manga") shouldBe 2L
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `restoring a legacy old id row promotes it in place with its chapter and favorite`() {
        runBlocking {
            val driver = newDriver()
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val repository = restoreRepository(database)
                driver.insertManga(
                    id = 21L,
                    sourceId = HitomiIdentity.OLD_SOURCE_ID,
                    url = "/doujinshi/old-legacy-slug-123.html",
                    favorite = true,
                )
                driver.insertChapter(mangaId = 21L, chapterId = 121L)

                restoreEntry(
                    repository = repository,
                    manga = hitomiManga(
                        source = DELEGATED,
                        url = CANONICAL_123,
                        title = "Promoted",
                        version = 5L,
                        lastModifiedAt = 50L,
                    ),
                )

                driver.mangaRows() shouldBe listOf(
                    Row(id = 21L, sourceId = DELEGATED, url = CANONICAL_123),
                )
                driver.titleOf(21L) shouldBe "Promoted"
                driver.favoriteOf(21L) shouldBe true
                driver.scalarLong("SELECT count(*) FROM chapter WHERE manga_id = 21") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM manga") shouldBe 1L
            } finally {
                driver.close()
            }
        }
    }

    private suspend fun restoreEntry(
        repository: RestoreRepositoryImpl,
        manga: Manga,
        isSync: Boolean = false,
        mergedEntries: List<RestoredMergedEntry> = emptyList(),
        mergeSettings: RestoredMergeSettings? = null,
    ) {
        repository.restoreManga(
            entries = listOf(
                RestoredManga(
                    manga = manga,
                    chapters = emptyList(),
                    categoryIds = null,
                    history = emptyList(),
                    tracks = emptyList(),
                    excludedScanlators = emptyList(),
                    mergedEntries = mergedEntries,
                    mergeSettings = mergeSettings,
                    mergedMangaReferencesIncluded = mergedEntries.isNotEmpty(),
                ),
            ),
            isSync = isSync,
            restoreCategories = false,
            restoreTracking = true,
            restoreHistory = true,
            restoreCustomInfo = true,
            removeMissingChaptersBefore = null,
            update = { it.toMangaUpdate() },
        )
    }

    private fun hitomiManga(
        source: Long,
        url: String,
        title: String,
        version: Long,
        lastModifiedAt: Long,
    ) = Manga.create().copy(
        id = 0L,
        source = source,
        favorite = true,
        dateAdded = Instant.fromEpochMilliseconds(1_000),
        url = url,
        ogTitle = title,
        updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
        initialized = true,
        lastModifiedAt = lastModifiedAt,
        favoriteModifiedAt = 500L,
        version = version,
        notes = "",
        memo = JsonObject(emptyMap()),
    )

    private fun mergedManga(version: Long, lastModifiedAt: Long) = Manga.create().copy(
        id = 1L,
        source = MERGED_SOURCE,
        favorite = true,
        dateAdded = Instant.fromEpochMilliseconds(1_000),
        url = "/merge",
        ogTitle = "Merged",
        updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
        initialized = true,
        lastModifiedAt = lastModifiedAt,
        favoriteModifiedAt = 500L,
        version = version,
        notes = "",
        memo = JsonObject(emptyMap()),
    )

    private fun restoreRepository(database: Database) = RestoreRepositoryImpl(
        database = database,
        mangaRepository = MangaRepositoryImpl(database),
        chapterRepository = ChapterRepositoryImpl(database),
        trackRepository = TrackRepositoryImpl(database),
    )

    private suspend fun entries(database: Database, mergeId: Long): List<MergedEntry> = database.mergedQueries
        .selectEntriesByMergeId(mergeId, MergedMangaMapper::mapEntry)
        .awaitAsList()

    private suspend fun settings(database: Database, mergeId: Long): MergeSettings = database.mergedQueries
        .selectMerge(mergeId, MergedMangaMapper::mapMergeSettings)
        .awaitAsOneOrNull()!!

    private suspend fun newDriver(): SqlDriver {
        return JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also {
            Database.Schema.create(it).await()
        }
    }

    private suspend fun SqlDriver.insertManga(
        id: Long,
        sourceId: Long,
        url: String,
        version: Long = 1L,
        lastModifiedAt: Long = 1L,
        favorite: Boolean = false,
    ) {
        execute(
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
                123, $lastModifiedAt, $version, 0,
                ${if (favorite) 1000 else "NULL"}, ${if (favorite) 500 else "NULL"}, '[]', '[]', '[]', '{}', '{}')
            """.trimIndent(),
            0,
        ).await()
    }

    private suspend fun SqlDriver.insertMerge(mergeId: Long, sortMode: Int = 0) {
        execute(
            null,
            "INSERT INTO merge(manga_id, chapter_sort_mode, info_manga_id) VALUES ($mergeId, $sortMode, NULL)",
            0,
        ).await()
    }

    private suspend fun SqlDriver.insertEntry(
        mergeId: Long,
        mangaId: Long,
        priority: Long = 1L,
        downloadChapters: Boolean = false,
    ) {
        execute(
            null,
            """
            INSERT INTO merged_entry(
                merge_id, manga_id, fetch_chapter_updates, download_chapters, chapter_priority
            ) VALUES (
                $mergeId, $mangaId, 1, ${if (downloadChapters) 1 else 0}, $priority
            )
            """.trimIndent(),
            0,
        ).await()
    }

    private data class Row(val id: Long, val sourceId: Long, val url: String)

    private fun SqlDriver.mangaRows(): List<Row> =
        executeQuery(
            null,
            "SELECT id, source_id, remote_url FROM manga ORDER BY id",
            { cursor ->
                val rows = mutableListOf<Row>()
                while (cursor.next().value) {
                    rows += Row(cursor.getLong(0)!!, cursor.getLong(1)!!, cursor.getString(2)!!)
                }
                QueryResult.Value(rows.toList())
            },
            0,
        ).value

    private fun SqlDriver.titleOf(id: Long): String? =
        executeQuery(
            null,
            "SELECT remote_title FROM manga WHERE id = $id",
            { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getString(0) else null) },
            0,
        ).value

    private fun SqlDriver.favoriteOf(id: Long): Boolean? =
        executeQuery(
            null,
            "SELECT user_favorite_at FROM manga WHERE id = $id",
            { cursor ->
                QueryResult.Value(
                    if (cursor.next().value) cursor.getLong(0) != null else null,
                )
            },
            0,
        ).value

    private suspend fun SqlDriver.scalarLong(sql: String): Long? = executeQuery(
        null,
        sql,
        { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) else null) },
        0,
    ).value

    private suspend fun SqlDriver.insertChapter(mangaId: Long, chapterId: Long) {
        execute(
            null,
            """
            INSERT INTO chapter(
                id, manga_id, remote_url, remote_name, remote_number, remote_order, remote_memo,
                user_read, user_bookmark, user_last_page_read, state_date_fetch,
                last_modified_at, version, is_syncing, remote_scanlators, remote_content_access,
                remote_stats, remote_has_music
            ) VALUES (
                $chapterId, $mangaId, '/chapter/$chapterId', 'Chapter', 1.0, 1, CAST('{}' AS BLOB),
                1, 1, 5, 100, 10, 1, 0, '[]', 0, '{}', 0
            )
            """.trimIndent(),
            0,
        ).await()
    }

    private companion object {
        val DELEGATED = HitomiIdentity.SOURCE_IDS.first()
        val ANOTHER_LANGUAGE = HitomiIdentity.SOURCE_IDS[1]
        const val CANONICAL_123 = "https://hitomi.la/galleries/123.html"
        const val CANONICAL_456 = "https://hitomi.la/galleries/456.html"
        const val MERGED_SOURCE = 100L
    }
}
// KUN <--
