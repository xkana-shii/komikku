// KUN -->
package eu.kanade.tachiyomi.data.backup.restore.restorers

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.source.FeedSavedSearchRepositoryImpl
import tachiyomi.data.source.SavedSearchRepositoryImpl
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.domain.source.repository.FeedSavedSearchRepository
import tachiyomi.domain.source.repository.SavedSearchRepository

/**
 * Guards the saved-search half of the backup/sync restore. A payload may carry two saved searches
 * that share a (source, name) pair (pre-upgrade backups provably do; migration 69 dedupes for that
 * reason). The unique index on saved_search(source, name) rejects the second row, and because
 * `restoreSavedSearches` runs first inside `BackupRestorer`'s `coroutineScope`, a throw there aborts
 * the whole restore and every sync run. The restorer must collapse the incoming list instead.
 *
 * Everything below runs against a real in-memory SQLDelight database so the unique index and the
 * feed -> saved_search resolution are the ones the app actually uses.
 */
class SavedSearchRestorerTest {

    private class Harness(val driver: SqlDriver, val database: Database) {
        val savedSearchRepository: SavedSearchRepository = SavedSearchRepositoryImpl(database)
        val feedSavedSearchRepository: FeedSavedSearchRepository = FeedSavedSearchRepositoryImpl(database)
        val savedSearchRestorer = SavedSearchRestorer(savedSearchRepository)
        val feedRestorer = FeedRestorer(feedSavedSearchRepository, savedSearchRepository)
    }

    private fun withHarness(block: suspend Harness.() -> Unit): Unit = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            val harness = Harness(driver, DatabaseBindings.providesDatabase(driver))
            harness.block()
        } finally {
            driver.close()
        }
    }

    private fun duplicateSearches(source: Long) = listOf(
        BackupSavedSearch(name = "Dupe", query = "first", filterList = """{"tag":"a"}""", source = source),
        BackupSavedSearch(name = "Dupe", query = "second", filterList = """{"tag":"b"}""", source = source),
    )

    @Test
    fun `two same-name saved searches collapse to one on a fresh database`() = withHarness {
        // The exception this used to throw was the unique-index violation on the second insert.
        savedSearchRestorer.restoreSavedSearches(duplicateSearches(source = 1L))

        val rows = savedSearchRepository.getBySourceId(1L)
        rows.size shouldBe 1
        // Last incoming row wins, matching upstream's upsert/overwrite semantics.
        rows.single().name shouldBe "Dupe"
        rows.single().query shouldBe "second"
        rows.single().filtersJson shouldBe """{"tag":"b"}"""
    }

    @Test
    fun `duplicate saved searches restore onto a non-empty database without wiping it`() = withHarness {
        val existingId = savedSearchRepository.upsert(
            source = 1L,
            name = "Dupe",
            query = "old",
            filtersJson = """{"tag":"old"}""",
        )
        val existingFeedId = feedSavedSearchRepository.insert(
            FeedSavedSearch(
                id = -1L,
                source = 1L,
                savedSearch = existingId,
                global = false,
                feedOrder = 0L,
            ),
        )

        savedSearchRestorer.restoreSavedSearches(duplicateSearches(source = 1L))

        val rows = savedSearchRepository.getBySourceId(1L)
        rows.size shouldBe 1
        // The existing row is updated in place, not deleted and re-inserted.
        rows.single().id shouldBe existingId
        rows.single().query shouldBe "second"

        // The pre-existing feed survives and still resolves to the (same) saved search row.
        val feeds = feedSavedSearchRepository.getAllWithSavedSearch()
        feeds.size shouldBe 1
        feeds.single().feed.id shouldBe existingFeedId
        feeds.single().feed.savedSearch shouldBe existingId
        feeds.single().savedSearch?.id shouldBe existingId
    }

    @Test
    fun `a feed referencing the collided-away search points at the survivor`() = withHarness {
        savedSearchRestorer.restoreSavedSearches(duplicateSearches(source = 1L))
        val survivorId = savedSearchRepository.getBySourceId(1L).single().id

        // This feed carries the dropped row's filters, so it no longer matches the survivor's
        // filters; it must still be attached to the surviving row, not to a dropped id or NULL.
        feedRestorer.restoreFeeds(
            listOf(
                BackupFeed(
                    source = 1L,
                    global = false,
                    savedSearch = BackupSavedSearch(
                        name = "Dupe",
                        query = "first",
                        filterList = """{"tag":"a"}""",
                        source = 1L,
                    ),
                ),
            ),
        )

        val feeds = feedSavedSearchRepository.getAllWithSavedSearch()
        feeds.size shouldBe 1
        feeds.single().feed.savedSearch shouldBe survivorId
        feeds.single().savedSearch?.id shouldBe survivorId
    }

    @Test
    fun `a second identical sync restore does not fail`() = withHarness {
        val payload = duplicateSearches(source = 1L)
        // The sync path calls the same restorer on every run; the first run already collapsed and
        // inserted the row, so the second must find it and be a no-op rather than re-insert.
        savedSearchRestorer.restoreSavedSearches(payload)
        savedSearchRestorer.restoreSavedSearches(payload)

        savedSearchRepository.getBySourceId(1L).size shouldBe 1
    }
}
// KUN <--
