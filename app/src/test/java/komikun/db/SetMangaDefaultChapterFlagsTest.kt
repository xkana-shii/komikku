package komikun.db

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.SetMangaChapterFlags
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository

class SetMangaDefaultChapterFlagsTest {

    @Test
    fun `a manga whose stored flags already match the defaults is not written`(): Unit = runBlocking {
        val repository = mockk<MangaRepository>(relaxed = true)
        coEvery { repository.getMangaByIdOrNull(7L) } returns
            Manga.create().copy(id = 7L, chapterFlags = Manga.CHAPTER_SHOW_UNREAD)
        val preferences = LibraryPreferences(InMemoryPreferenceStore())
        preferences.filterChapterByRead.set(Manga.CHAPTER_SHOW_UNREAD)
        val interactor = interactor(preferences, repository)

        interactor.await(Manga.create().copy(id = 7L, chapterFlags = Manga.CHAPTER_SHOW_UNREAD))

        coVerify(exactly = 0) { repository.updateAll(any()) }
    }

    @Test
    fun `a stale snapshot equal to the defaults still writes when the stored flags differ`(): Unit = runBlocking {
        val repository = mockk<MangaRepository>(relaxed = true)
        coEvery { repository.getMangaByIdOrNull(7L) } returns
            Manga.create().copy(id = 7L, chapterFlags = 0L)
        coEvery { repository.updateAll(any()) } returns true
        val preferences = LibraryPreferences(InMemoryPreferenceStore())
        preferences.filterChapterByRead.set(Manga.CHAPTER_SHOW_UNREAD)
        val interactor = interactor(preferences, repository)

        // The screen's snapshot is stale: it already looks like the computed default, while the
        // stored row is still different and must be updated.
        interactor.await(Manga.create().copy(id = 7L, chapterFlags = Manga.CHAPTER_SHOW_UNREAD))

        coVerify(exactly = 1) {
            repository.updateAll(
                match { updates ->
                    updates.size == 1 &&
                        updates.single().id == 7L &&
                        updates.single().chapterFlags == Manga.CHAPTER_SHOW_UNREAD
                },
            )
        }
    }

    @Test
    fun `a stale snapshot differing from the defaults is not written when the stored flags match`(): Unit =
        runBlocking {
            val repository = mockk<MangaRepository>(relaxed = true)
            coEvery { repository.getMangaByIdOrNull(7L) } returns
                Manga.create().copy(id = 7L, chapterFlags = Manga.CHAPTER_SHOW_UNREAD)
            val preferences = LibraryPreferences(InMemoryPreferenceStore())
            preferences.filterChapterByRead.set(Manga.CHAPTER_SHOW_UNREAD)
            val interactor = interactor(preferences, repository)

            // The stored row already matches the default even though the stale snapshot says not.
            interactor.await(Manga.create().copy(id = 7L, chapterFlags = 0L))

            coVerify(exactly = 0) { repository.updateAll(any()) }
        }

    @Test
    fun `different flags update the manga once with the computed flags`(): Unit = runBlocking {
        val repository = mockk<MangaRepository>(relaxed = true)
        coEvery { repository.getMangaByIdOrNull(7L) } returns
            Manga.create().copy(id = 7L, chapterFlags = 0L)
        coEvery { repository.updateAll(any()) } returns true
        val preferences = LibraryPreferences(InMemoryPreferenceStore())
        preferences.filterChapterByRead.set(Manga.CHAPTER_SHOW_UNREAD)
        val interactor = interactor(preferences, repository)

        interactor.await(Manga.create().copy(id = 7L, chapterFlags = 0L))

        coVerify(exactly = 1) {
            repository.updateAll(
                match { updates ->
                    updates.size == 1 &&
                        updates.single().id == 7L &&
                        updates.single().chapterFlags == Manga.CHAPTER_SHOW_UNREAD
                },
            )
        }
    }

    @Test
    fun `awaitAll updates only favorites whose flags differ`(): Unit = runBlocking {
        val repository = mockk<MangaRepository>(relaxed = true)
        coEvery { repository.getFavorites() } returns listOf(
            Manga.create().copy(id = 1L, chapterFlags = Manga.CHAPTER_SHOW_UNREAD),
            Manga.create().copy(id = 2L, chapterFlags = 0L),
            Manga.create().copy(id = 3L, chapterFlags = Manga.CHAPTER_SHOW_UNREAD),
            Manga.create().copy(id = 4L, chapterFlags = Manga.CHAPTER_SORT_ASC),
        )
        val updates = mutableListOf<List<MangaUpdate>>()
        coEvery { repository.updateAll(capture(updates)) } returns true
        val preferences = LibraryPreferences(InMemoryPreferenceStore())
        preferences.filterChapterByRead.set(Manga.CHAPTER_SHOW_UNREAD)
        val interactor = interactor(preferences, repository)

        interactor.awaitAll()

        updates.size shouldBe 1
        updates.single().map { it.id } shouldBe listOf(2L, 4L)
        updates.single().map { it.chapterFlags } shouldBe listOf(
            Manga.CHAPTER_SHOW_UNREAD,
            Manga.CHAPTER_SHOW_UNREAD,
        )
    }

    @Test
    fun `awaitAll does not write when every favorite already matches`(): Unit = runBlocking {
        val repository = mockk<MangaRepository>(relaxed = true)
        coEvery { repository.getFavorites() } returns listOf(
            Manga.create().copy(id = 1L, chapterFlags = Manga.CHAPTER_SHOW_UNREAD),
        )
        val preferences = LibraryPreferences(InMemoryPreferenceStore())
        preferences.filterChapterByRead.set(Manga.CHAPTER_SHOW_UNREAD)
        val interactor = interactor(preferences, repository)

        interactor.awaitAll()

        coVerify(exactly = 0) { repository.updateAll(any()) }
    }

    @Test
    fun `matching flags leave the database row's version and timestamp untouched while changed flags bump them once`(): Unit = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            val database = DatabaseBindings.providesDatabase(driver)
            val repository = MangaRepositoryImpl(database)
            val preferences = LibraryPreferences(InMemoryPreferenceStore())
            val interactor = interactor(preferences, repository)
            driver.insertManga(id = 1L, chapterFlags = 0L)

            interactor.await(repository.getMangaById(1L))

            driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 1") shouldBe 0L
            driver.scalarLong("SELECT version FROM manga WHERE id = 1") shouldBe 1L
            driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 1") shouldBe 10L

            preferences.filterChapterByRead.set(Manga.CHAPTER_SHOW_UNREAD)
            interactor.await(repository.getMangaById(1L))

            driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 1") shouldBe
                Manga.CHAPTER_SHOW_UNREAD
            driver.scalarLong("SELECT version FROM manga WHERE id = 1") shouldBe 2L
            (driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 1") ?: 0L > 10L) shouldBe true
        } finally {
            driver.close()
        }
    }

    @Test
    fun `a stale snapshot equal to defaults still updates the stored row in the database`(): Unit = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            val database = DatabaseBindings.providesDatabase(driver)
            val repository = MangaRepositoryImpl(database)
            val preferences = LibraryPreferences(InMemoryPreferenceStore())
            preferences.filterChapterByRead.set(Manga.CHAPTER_SHOW_UNREAD)
            val interactor = interactor(preferences, repository)
            driver.insertManga(id = 1L, chapterFlags = 0L)
            val staleSnapshot = Manga.create().copy(id = 1L, chapterFlags = Manga.CHAPTER_SHOW_UNREAD)

            interactor.await(staleSnapshot)

            driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 1") shouldBe
                Manga.CHAPTER_SHOW_UNREAD
            driver.scalarLong("SELECT version FROM manga WHERE id = 1") shouldBe 2L
            (driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 1") ?: 0L > 10L) shouldBe true
        } finally {
            driver.close()
        }
    }

    @Test
    fun `a stale snapshot differing from defaults leaves a matching stored row untouched`(): Unit = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            val database = DatabaseBindings.providesDatabase(driver)
            val repository = MangaRepositoryImpl(database)
            val preferences = LibraryPreferences(InMemoryPreferenceStore())
            preferences.filterChapterByRead.set(Manga.CHAPTER_SHOW_UNREAD)
            val interactor = interactor(preferences, repository)
            driver.insertManga(id = 1L, chapterFlags = Manga.CHAPTER_SHOW_UNREAD)
            val staleSnapshot = Manga.create().copy(id = 1L, chapterFlags = 0L)

            interactor.await(staleSnapshot)

            driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 1") shouldBe
                Manga.CHAPTER_SHOW_UNREAD
            driver.scalarLong("SELECT version FROM manga WHERE id = 1") shouldBe 1L
            driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 1") shouldBe 10L
        } finally {
            driver.close()
        }
    }

    @Test
    fun `awaitAll in the database only writes the favorite with mismatched flags`(): Unit = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            val database = DatabaseBindings.providesDatabase(driver)
            val repository = MangaRepositoryImpl(database)
            val preferences = LibraryPreferences(InMemoryPreferenceStore())
            preferences.filterChapterByRead.set(Manga.CHAPTER_SHOW_UNREAD)
            val interactor = interactor(preferences, repository)
            driver.insertManga(id = 1L, chapterFlags = Manga.CHAPTER_SHOW_UNREAD)
            driver.insertManga(id = 2L, chapterFlags = 0L)

            interactor.awaitAll()

            driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 1") shouldBe
                Manga.CHAPTER_SHOW_UNREAD
            driver.scalarLong("SELECT version FROM manga WHERE id = 1") shouldBe 1L
            driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 1") shouldBe 10L
            driver.scalarLong("SELECT user_chapter_flags FROM manga WHERE id = 2") shouldBe
                Manga.CHAPTER_SHOW_UNREAD
            driver.scalarLong("SELECT version FROM manga WHERE id = 2") shouldBe 2L
            (driver.scalarLong("SELECT last_modified_at FROM manga WHERE id = 2") ?: 0L > 10L) shouldBe true
        } finally {
            driver.close()
        }
    }

    private fun interactor(
        preferences: LibraryPreferences,
        repository: MangaRepository,
    ) = SetMangaDefaultChapterFlags(
        libraryPreferences = preferences,
        setMangaChapterFlags = SetMangaChapterFlags(repository),
        getFavorites = GetFavorites(repository),
        mangaRepository = repository,
    )

    private suspend fun SqlDriver.insertManga(
        id: Long,
        chapterFlags: Long,
        favoriteAt: Long = 1_000L,
        version: Long = 1L,
        lastModifiedAt: Long = 10L,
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
                $id, 1, '/manga/$id', 'Title', 0, 0,
                '{}', '', 0, $chapterFlags,
                0, 1, NULL,
                123, $lastModifiedAt, $version, 0,
                $favoriteAt, 500, '[]', '[]', '[]', '{}', '{}')
            """.trimIndent(),
            0,
        ).await()
    }

    private fun SqlDriver.scalarLong(sql: String): Long? =
        executeQuery(
            null,
            sql,
            { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) else null) },
            0,
        ).value
}
