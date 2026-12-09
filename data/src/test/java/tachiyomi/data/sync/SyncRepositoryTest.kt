// KUN -->
package tachiyomi.data.sync

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.source.SourceCategoryRepositoryImpl
import tachiyomi.domain.source.model.SyncedSourceCategory

/**
 * SY-specific file
 *
 * The sync apply leaves `state_is_syncing = 1` on every row it touches so the trigger does not bump
 * the versions it just wrote. This guards that the reset clears the source-category flag with the
 * others; if it did not, a synced source category would keep the flag set forever and never version
 * again after the user edited it.
 */
class SyncRepositoryTest {

    @Test
    fun `resetting all syncing clears the flag a source category restore left behind`() {
        runBlocking {
            val driver = newDriver()
            try {
                val database = DatabaseBindings.providesDatabase(driver)
                val sourceCategories = SourceCategoryRepositoryImpl(database)
                val repository = SyncRepositoryImpl(database)

                sourceCategories.applySynced(
                    listOf(
                        SyncedSourceCategory(
                            name = "A",
                            order = 0,
                            version = 1,
                            uid = 7,
                            lastModifiedAt = 0,
                            sourceIds = emptyList(),
                        ),
                    ),
                )
                // applySynced inserts with the flag set, so this is the state the reset has to clear.
                driver.scalarLong("SELECT count(*) FROM source_category WHERE state_is_syncing = 1") shouldBe 1L

                repository.resetSyncing()

                driver.scalarLong("SELECT count(*) FROM source_category WHERE state_is_syncing = 1") shouldBe 0L
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `resetting all syncing leaves nothing to reset on a library without source categories`() {
        runBlocking {
            val driver = newDriver()
            try {
                val repository = SyncRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                repository.resetSyncing()

                driver.scalarLong("SELECT count(*) FROM source_category WHERE state_is_syncing = 1") shouldBe 0L
            } finally {
                driver.close()
            }
        }
    }

    private suspend fun newDriver(): SqlDriver =
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { Database.Schema.create(it).await() }

    private fun SqlDriver.scalarLong(sql: String): Long? =
        executeQuery(
            null,
            sql,
            { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) else null) },
            0,
        ).value
}
// KUN <--
