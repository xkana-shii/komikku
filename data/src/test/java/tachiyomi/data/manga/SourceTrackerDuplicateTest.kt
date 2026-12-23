// KNS -->
package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings

class SourceTrackerDuplicateTest {

    @Test
    fun `library entries given the same tracker id by their sources are found`(): Unit = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            val rows = listOf(
                Triple(1, "NULL", """{"anilist":"10","mal":"20"}"""),
                Triple(2, "1000", """{"anilist":"10"}"""),
                // The same number on another tracker is another series.
                Triple(3, "1000", """{"mal":"10"}"""),
                Triple(4, "NULL", """{"anilist":"10"}"""),
                Triple(5, "1000", "{}"),
            )
            rows.forEach { (id, favorite, trackers) ->
                driver.execute(
                    null,
                    """
                    INSERT INTO manga(
                        id, source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                        remote_alt_titles, remote_external_links, remote_extra_info, remote_trackers, remote_stats,
                        user_favorite_at, user_notes, user_reader_flags, user_chapter_flags,
                        state_chapter_fetch_interval, state_initialized
                    ) VALUES ($id, 1, '/m/$id', 'm$id', 0, 0, X'7B7D', '["Other $id"]', '[]', '[]', '$trackers', '{}',
                        $favorite, '', 0, 0, 0, 1)
                    """.trimIndent(),
                    0,
                ).await()
            }
            val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

            repository.getSourceTrackerDuplicateMangaIds(1) shouldContainExactlyInAnyOrder listOf(2L)
            repository.getSourceTrackerDuplicateMangaIds(5) shouldBe emptyList()
            repository.getDuplicateCandidateKeys(2).associate { it.id to it.altTitles } shouldBe
                mapOf(3L to listOf("Other 3"), 5L to listOf("Other 5"))
        } finally {
            driver.close()
        }
    }
}
// KNS <--
