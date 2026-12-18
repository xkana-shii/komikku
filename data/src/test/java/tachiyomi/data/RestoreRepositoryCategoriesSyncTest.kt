// KUN -->
package tachiyomi.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test
import tachiyomi.data.backup.RestoreRepositoryImpl
import tachiyomi.data.category.CategoryMapper
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.backup.model.RestoredManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.toMangaUpdate
import kotlin.time.Instant

/**
 * Clearing a manga's categories from a sync answer is gated on the restorer having been told the
 * answer lists every category and on the server copy being strictly newer than the local row. At an
 * equal version, or when the request is not a category-replacing sync, local categories stay.
 */
class RestoreRepositoryCategoriesSyncTest {

    @Test
    fun `a sync restore removes a manga from every category when the server copy has none`() {
        runBlocking {
            withFixture { fixture ->
                val first = fixture.categories("A", "B").first()
                fixture.restoreInto(isSync = false, version = 3, categoryIds = listOf(first))

                fixture.restoreInto(
                    isSync = true,
                    version = SERVER_VERSION,
                    categoryIds = emptyList(),
                    replacesCategories = true,
                )

                fixture.localCategories() shouldBe emptyList()
                fixture.localManga().version shouldBe SERVER_VERSION
            }
        }
    }

    @Test
    fun `a sync restore moves a manga to the category of the server copy`() {
        runBlocking {
            withFixture { fixture ->
                val (first, second) = fixture.categories("A", "B")
                fixture.restoreInto(isSync = false, version = 3, categoryIds = listOf(first))

                fixture.restoreInto(
                    isSync = true,
                    version = SERVER_VERSION,
                    categoryIds = listOf(second),
                    replacesCategories = true,
                )

                fixture.localCategories() shouldBe listOf(second)
            }
        }
    }

    @Test
    fun `a sync restore adds the second category of the server copy`() {
        runBlocking {
            withFixture { fixture ->
                val (first, second) = fixture.categories("A", "B")
                fixture.restoreInto(isSync = false, version = 3, categoryIds = listOf(first))

                fixture.restoreInto(
                    isSync = true,
                    version = SERVER_VERSION,
                    categoryIds = listOf(first, second),
                    replacesCategories = true,
                )

                fixture.localCategories() shouldBe listOf(first, second)
            }
        }
    }

    @Test
    fun `a sync restore that changes the categories does not raise the version of the manga`() {
        runBlocking {
            withFixture { fixture ->
                val (first, second) = fixture.categories("A", "B")
                fixture.restoreInto(isSync = false, version = 3, categoryIds = listOf(first, second))

                fixture.restoreInto(
                    isSync = true,
                    version = SERVER_VERSION,
                    categoryIds = emptyList(),
                    replacesCategories = true,
                )

                fixture.localManga().version shouldBe SERVER_VERSION
            }
        }
    }

    @Test
    fun `a sync restore at the local version keeps the categories when the server copy has none`() {
        runBlocking {
            withFixture { fixture ->
                val first = fixture.categories("A", "B").first()
                fixture.restoreInto(isSync = false, version = SERVER_VERSION, categoryIds = listOf(first))
                fixture.localManga().version shouldBe SERVER_VERSION

                fixture.restoreInto(
                    isSync = true,
                    version = SERVER_VERSION,
                    categoryIds = emptyList(),
                    replacesCategories = true,
                )

                fixture.localCategories() shouldBe listOf(first)
            }
        }
    }

    @Test
    fun `a sync restore adds a manga the device does not have without categories`() {
        runBlocking {
            withFixture { fixture ->
                fixture.categories("A", "B")

                fixture.restoreInto(
                    isSync = true,
                    version = SERVER_VERSION,
                    categoryIds = emptyList(),
                    replacesCategories = true,
                )

                fixture.localCategories() shouldBe emptyList()
            }
        }
    }

    @Test
    fun `a sync restore that says nothing about categories leaves them alone`() {
        runBlocking {
            withFixture { fixture ->
                val first = fixture.categories("A", "B").first()
                fixture.restoreInto(isSync = false, version = 3, categoryIds = listOf(first))

                fixture.restoreInto(
                    isSync = true,
                    version = SERVER_VERSION,
                    categoryIds = emptyList(),
                    replacesCategories = false,
                )

                fixture.localCategories() shouldBe listOf(first)
            }
        }
    }

    @Test
    fun `a sync restore keeps the categories of a manga changed locally after the upload`() {
        runBlocking {
            withFixture { fixture ->
                val first = fixture.categories("A", "B").first()
                fixture.restoreInto(isSync = false, version = SERVER_VERSION + 1, categoryIds = listOf(first))

                fixture.restoreInto(
                    isSync = true,
                    version = SERVER_VERSION,
                    categoryIds = emptyList(),
                    replacesCategories = true,
                )

                fixture.localCategories() shouldBe listOf(first)
            }
        }
    }

    @Test
    fun `a file restore without categories leaves the categories of a manga alone`() {
        runBlocking {
            withFixture { fixture ->
                val first = fixture.categories("A", "B").first()
                fixture.restoreInto(isSync = false, version = 3, categoryIds = listOf(first))

                fixture.restoreInto(
                    isSync = false,
                    version = SERVER_VERSION,
                    categoryIds = emptyList(),
                    replacesCategories = true,
                )

                fixture.localCategories() shouldBe listOf(first)
            }
        }
    }

    @Test
    fun `a file restore replaces the categories of a manga with the backed up ones`() {
        runBlocking {
            withFixture { fixture ->
                val (first, second) = fixture.categories("A", "B")
                fixture.restoreInto(isSync = false, version = 3, categoryIds = listOf(first))

                fixture.restoreInto(
                    isSync = false,
                    version = SERVER_VERSION,
                    categoryIds = listOf(second),
                    replacesCategories = false,
                )

                fixture.localCategories() shouldBe listOf(second)
            }
        }
    }

    private suspend fun withFixture(block: suspend (Fixture) -> Unit) {
        val fixture = Fixture()
        try {
            block(fixture)
        } finally {
            fixture.close()
        }
    }

    private class Fixture {
        private val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        private val database = DatabaseBindings.providesDatabase(driver)
        private val mangaRepository = MangaRepositoryImpl(database)
        private val repository = RestoreRepositoryImpl(
            database = database,
            mangaRepository = mangaRepository,
            chapterRepository = ChapterRepositoryImpl(database),
            trackRepository = TrackRepositoryImpl(database),
        )

        init {
            runBlocking { Database.Schema.create(driver).await() }
        }

        fun close() = driver.close()

        suspend fun categories(vararg names: String): List<Long> {
            names.forEachIndexed { index, name ->
                driver.execute("INSERT INTO category(name, `order`, flags) VALUES ('$name', $index, 0)")
            }
            return names.map { name ->
                database.categoryQueries.getCategories(CategoryMapper::mapCategory).awaitAsList()
                    .single { it.name == name }.id
            }
        }

        suspend fun localCategories(): List<Long> = driver.categoryIds(1L)

        suspend fun localManga(): Manga =
            mangaRepository.getMangaByUrlAndSourceId("/manga/1", 1L)!!

        suspend fun restoreInto(
            isSync: Boolean,
            version: Long,
            categoryIds: List<Long>,
            replacesCategories: Boolean = false,
        ) {
            val entry = RestoredManga(
                manga = manga(version),
                chapters = emptyList(),
                categoryIds = categoryIds,
                history = emptyList(),
                tracks = emptyList(),
                excludedScanlators = emptyList(),
                replacesCategories = replacesCategories,
            )
            repository.restoreManga(listOf(entry), isSync = isSync) { it.toMangaUpdate() }
        }

        private fun manga(version: Long) = Manga.create().copy(
            id = 1L,
            source = 1L,
            favorite = true,
            dateAdded = Instant.fromEpochMilliseconds(1_000),
            url = "/manga/1",
            ogTitle = "Title",
            ogArtist = null,
            ogAuthor = null,
            ogThumbnailUrl = null,
            ogDescription = null,
            ogGenre = null,
            ogStatus = 0L,
            updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
            initialized = true,
            lastModifiedAt = 20L,
            favoriteModifiedAt = 500L,
            version = version,
            notes = "",
            memo = JsonObject(emptyMap()),
        )
    }

    private companion object {
        const val SERVER_VERSION = 10L
    }
}

private suspend fun SqlDriver.execute(sql: String) {
    execute(null, sql, 0).await()
}

private suspend fun SqlDriver.categoryIds(mangaId: Long): List<Long> =
    executeQuery(
        null,
        "SELECT category_id FROM manga_category WHERE manga_id = $mangaId ORDER BY category_id",
        { cursor ->
            val ids = mutableListOf<Long>()
            while (cursor.next().value) ids += cursor.getLong(0)!!
            QueryResult.Value(ids.toList())
        },
        0,
    ).value!!

// KUN <--
