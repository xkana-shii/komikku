// KNS -->
package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.backup.RestoreRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.data.updates.UpdatesRepositoryImpl
import tachiyomi.domain.backup.model.RestoredManga
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.matchesLanguageFilter
import tachiyomi.domain.manga.model.toMangaUpdate
import kotlin.time.Instant

/** The chapter language filter on ordinary entries (4) and on a merge (1) of two entries (2 and 3). */
class IncludedLanguageTest {

    private val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private val database: Database = DatabaseBindings.providesDatabase(driver)
    private val manga = MangaRepositoryImpl(database)
    private val chapters = ChapterRepositoryImpl(database)

    @AfterEach
    fun close() {
        driver.close()
    }

    @Test
    fun `no included language shows every chapter`(): Unit = runBlocking {
        seed()
        listed(4) shouldContainExactlyInAnyOrder listOf("/d/en", "/d/fr", "/d/none")
        total(4) shouldBe 3
    }

    @Test
    fun `an included language hides the others everywhere but keeps chapters without one`(): Unit = runBlocking {
        seed()
        manga.setIncludedLanguages(4, setOf("en"))

        listed(4) shouldContainExactlyInAnyOrder listOf("/d/en", "/d/none")
        total(4) shouldBe 2
        updates(4) shouldContainExactlyInAnyOrder listOf("/d/en", "/d/none")
        chapters.getChapterByMangaId(4, applyFilter = false).size shouldBe 3
        chapters.getChapterByMangaId(4, applyFilter = false)
            .filter { it.matchesLanguageFilter(setOf("en")) }
            .map(Chapter::url) shouldContainExactlyInAnyOrder listed(4)
    }

    @Test
    fun `a merge filters its entries by the language set on the merge`(): Unit = runBlocking {
        seed()
        chapters.getLanguagesByMergeIdAsFlow(1).first() shouldContainExactlyInAnyOrder listOf("en", "fr")
        manga.setIncludedLanguages(1, setOf("fr"))

        chapters.getDedupedMergedChapters(1, sortMode = 0, applyFilter = true)
            .map(Chapter::url) shouldContainExactlyInAnyOrder listOf("/b/fr")
        total(1) shouldBe 1
        updates(1) shouldContainExactlyInAnyOrder listOf("/b/fr")
    }

    @Test
    fun `changing the languages bumps the entry for sync`(): Unit = runBlocking {
        seed()
        val before = manga.getMangaById(4).version
        manga.setIncludedLanguages(4, setOf("en"))
        val after = manga.getMangaById(4).version
        (after > before) shouldBe true
        manga.setIncludedLanguages(4, setOf("en"))
        manga.getMangaById(4).version shouldBe after
    }

    @Test
    fun `a backup only adds languages while a newer sync payload replaces them`(): Unit = runBlocking {
        seed()
        manga.setIncludedLanguages(4, setOf("en"))

        restore(listOf("fr"), isSync = false)
        manga.getIncludedLanguages(4) shouldBe setOf("en", "fr")
        restore(emptyList(), isSync = false)
        manga.getIncludedLanguages(4) shouldBe setOf("en", "fr")

        restore(listOf("fr"), isSync = true, versionOffset = 1)
        manga.getIncludedLanguages(4) shouldBe setOf("fr")
        restore(emptyList(), isSync = true, versionOffset = -1)
        manga.getIncludedLanguages(4) shouldBe setOf("fr")
        restore(emptyList(), isSync = true, versionOffset = 1)
        manga.getIncludedLanguages(4) shouldBe emptySet()
    }

    private suspend fun restore(languages: List<String>, isSync: Boolean, versionOffset: Long = 0) {
        val local = manga.getMangaById(4)
        RestoreRepositoryImpl(database, manga, chapters, TrackRepositoryImpl(database)).restoreManga(
            entries = listOf(
                RestoredManga(
                    manga = local.copy(
                        version = local.version + versionOffset,
                        lastModifiedAt = local.lastModifiedAt + versionOffset,
                    ),
                    chapters = emptyList(),
                    categoryIds = null,
                    history = emptyList(),
                    tracks = emptyList(),
                    excludedScanlators = emptyList(),
                    includedLanguages = languages,
                ),
            ),
            isSync = isSync,
            restoreCategories = false,
            removeMissingChaptersBefore = null,
            update = { it.toMangaUpdate() },
        )
    }

    private suspend fun listed(id: Long) = chapters.getChapterByMangaId(id, applyFilter = true).map(Chapter::url)

    private suspend fun total(id: Long) = manga.getLibraryManga().single { it.id == id }.totalChapters

    private suspend fun updates(id: Long) = UpdatesRepositoryImpl(database).subscribeAll(
        after = Instant.fromEpochMilliseconds(0),
        limit = 100,
        unread = null,
        started = null,
        bookmarked = null,
        hideExcludedScanlators = false,
        includedCategories = emptyList(),
        excludedCategories = emptyList(),
    ).first().filter { it.mangaId == id }.map { it.chapterUrl }

    private suspend fun seed() {
        Database.Schema.create(driver).await()
        listOf(1L to 6969L, 2L to 1L, 3L to 1L, 4L to 1L).forEach { (id, source) ->
            val favorite = if (id == 1L || id == 4L) "1000" else "NULL"
            exec(
                """
                INSERT INTO manga(
                    id, source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                    remote_alt_titles, remote_external_links, remote_extra_info, remote_trackers, remote_stats,
                    user_favorite_at, user_notes, user_reader_flags, user_chapter_flags,
                    state_chapter_fetch_interval, state_initialized
                ) VALUES ($id, $source, '/m/$id', 'm$id', 0, 0, X'7B7D', '[]', '[]', '[]', '{}', '{}',
                    $favorite, '', 0, 0, 0, 1)
                """.trimIndent(),
            )
        }
        exec("INSERT INTO merge (manga_id, chapter_sort_mode, copy_read_state) VALUES (1, 0, 0)")
        exec("INSERT INTO merged_entry (merge_id, manga_id) VALUES (1, 2), (1, 3)")
        insertChapter(2, "/a/en", "en")
        insertChapter(3, "/b/fr", "fr")
        insertChapter(4, "/d/en", "en")
        insertChapter(4, "/d/fr", "fr")
        insertChapter(4, "/d/none", null)
    }

    private suspend fun insertChapter(mangaId: Long, url: String, language: String?) = exec(
        """
        INSERT INTO chapter(
            manga_id, remote_url, remote_name, remote_number, remote_order, remote_memo, remote_scanlators,
            remote_language, remote_content_access, remote_stats, remote_has_music, user_read, user_bookmark,
            user_last_page_read, remote_date_upload, state_date_fetch
        ) VALUES ($mangaId, '$url', '$url', '1', 0, X'7B7D', '[]', ${language?.let { "'$it'" } ?: "NULL"},
            0, '{}', 0, 0, 0, 0, 1500, 2000)
        """.trimIndent(),
    )

    private suspend fun exec(sql: String) {
        driver.execute(null, sql, 0).await()
    }
}
// KNS <--
