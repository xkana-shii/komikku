package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.Eh_favoritesQueries

class EhFavoritesHealTest {

    @Test
    fun `heal removes self-referenced rows`() = withDatabase { database ->
        val queries = database.eh_favoritesQueries
        queries.upsertFavorite("g1", "t1")
        queries.insertAlternative("g1", "t1", "g1", "t1")

        FavoritesEntryRepositoryImpl(database).healAlternatives() shouldBe 1
        queries.alternativeCount() shouldBe 0
    }

    @Test
    fun `heal keeps the older of a reverse duplicate pair`() = withDatabase { database ->
        val queries = database.eh_favoritesQueries
        queries.upsertFavorite("g1", "t1")
        queries.insertAlternative("g1", "t1", "g2", "t2")
        queries.insertAlternative("g2", "t2", "g1", "t1")

        FavoritesEntryRepositoryImpl(database).healAlternatives() shouldBe 1

        val remaining = queries.selectAllAlternatives { gid, _, otherGid, _ -> gid to otherGid }
            .awaitAsList()
        remaining shouldBe listOf("g1" to "g2")
    }

    @Test
    fun `heal removes orphaned rows`() = withDatabase { database ->
        val queries = database.eh_favoritesQueries
        queries.upsertFavorite("g1", "t1")
        queries.insertAlternative("g2", "t2", "g3", "t3")

        FavoritesEntryRepositoryImpl(database).healAlternatives() shouldBe 1
        queries.alternativeCount() shouldBe 0
    }

    @Test
    fun `heal keeps rows with a favorite on one side`() = withDatabase { database ->
        val queries = database.eh_favoritesQueries
        queries.upsertFavorite("g1", "t1")
        queries.insertAlternative("g1", "t1", "g2", "t2")

        FavoritesEntryRepositoryImpl(database).healAlternatives() shouldBe 0
        queries.alternativeCount() shouldBe 1
    }

    @Test
    fun `heal keeps rows with favorites on both sides`() = withDatabase { database ->
        val queries = database.eh_favoritesQueries
        queries.upsertFavorite("g1", "t1")
        queries.upsertFavorite("g2", "t2")
        queries.insertAlternative("g1", "t1", "g2", "t2")

        FavoritesEntryRepositoryImpl(database).healAlternatives() shouldBe 0
        queries.alternativeCount() shouldBe 1
    }

    @Test
    fun `heal is a no-op on a clean table`() = withDatabase { database ->
        val queries = database.eh_favoritesQueries
        queries.upsertFavorite("g1", "t1")
        queries.upsertFavorite("g2", "t2")
        queries.insertAlternative("g1", "t1", "g2", "t2")
        queries.insertAlternative("g2", "t2", "g3", "t3")

        FavoritesEntryRepositoryImpl(database).healAlternatives() shouldBe 0
        queries.alternativeCount() shouldBe 2
    }

    private fun withDatabase(block: suspend (Database) -> Unit) {
        runBlocking {
            val driver = newDriver()
            try {
                block(DatabaseBindings.providesDatabase(driver))
            } finally {
                driver.close()
            }
        }
    }

    private suspend fun newDriver(): SqlDriver {
        return JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also {
            Database.Schema.create(it).await()
        }
    }

    private suspend fun Eh_favoritesQueries.upsertFavorite(gid: String, token: String) {
        upsertEhFavorite(gid = gid, token = token, title = "t", category = 0)
    }

    private suspend fun Eh_favoritesQueries.insertAlternative(
        gid: String,
        token: String,
        otherGid: String,
        otherToken: String,
    ) {
        addAlternative(gid = gid, token = token, otherGid = otherGid, otherToken = otherToken)
    }

    private suspend fun Eh_favoritesQueries.alternativeCount(): Int =
        selectAllAlternatives { _, _, _, _ -> 1 }.awaitAsList().size
}
