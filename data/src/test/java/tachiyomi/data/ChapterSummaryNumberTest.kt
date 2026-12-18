// KUN -->
package tachiyomi.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.chapter.ChapterRepositoryImpl
import kotlin.math.abs

/**
 * `getChapterSummaryByMangaId` parses lettered chapter numbers like the merge queries and
 * `ChapterRecognition`: `10a` is 10.1, so a merge candidate with `10` and `10a` reports 10.1 rather
 * than the plain CAST's 10.0. Unrecognized numbers must not count as 0.
 */
class ChapterSummaryNumberTest {

    @Test
    fun `lettered chapter numbers are parsed as tenths in the summary`() = runBlocking {
        withChapters(listOf("10", "10a", "extra")) { summary ->
            (abs(summary.latestChapterNumber!! - 10.1) < 1e-9) shouldBe true
            summary.chapterCount shouldBe 3L
        }
    }

    @Test
    fun `a lettered chapter outranks the plain number before it`() = runBlocking {
        withChapters(listOf("9", "10a")) { summary ->
            (abs(summary.latestChapterNumber!! - 10.1) < 1e-9) shouldBe true
        }
    }

    @Test
    fun `a summary with no recognizable number is null rather than zero`() = runBlocking {
        withChapters(listOf("extra", "")) { summary ->
            summary.latestChapterNumber shouldBe null
            summary.chapterCount shouldBe 2L
        }
    }

    private suspend fun withChapters(numbers: List<String>, block: suspend (tachiyomi.domain.chapter.model.ChapterSummary) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            driver.execute(
                null,
                """
                INSERT INTO manga(
                    id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
                    remote_memo, user_notes, user_reader_flags, user_chapter_flags,
                    state_chapter_fetch_interval, state_initialized, remote_cover,
                    state_cover_last_modified, last_modified_at, version, is_syncing,
                    user_favorite_at, favorite_modified_at, remote_alt_titles,
                    remote_external_links, remote_extra_info, remote_trackers, remote_stats
                ) VALUES (
                    1, 1, '/manga/1', 'Title', 0, 0,
                    '{}', '', 0, 0,
                    0, 1, NULL,
                    123, 1, 0, 0,
                    1000, 500, '[]', '[]', '[]', '{}', '{}'
                )
                """.trimIndent(),
                0,
            ).await()
            numbers.forEachIndexed { index, number ->
                val quoted = "'" + number.replace("'", "''") + "'"
                driver.execute(
                    null,
                    """
                    INSERT INTO chapter(
                        id, manga_id, remote_url, remote_name, remote_number, remote_order,
                        remote_memo, user_read, user_bookmark, user_last_page_read, state_date_fetch,
                        last_modified_at, version, is_syncing, remote_scanlators,
                        remote_content_access, remote_stats, remote_has_music
                    ) VALUES (
                        ${index + 1}, 1, '/c/$index', '/c/$index', $quoted, $index,
                        '{}', 0, 0, 0, 1000,
                        10, 1, 0, '[]', 0, '{}', 0
                    )
                    """.trimIndent(),
                    0,
                ).await()
            }
            val repository = ChapterRepositoryImpl(DatabaseBindings.providesDatabase(driver))
            block(repository.getChapterSummaryByMangaId(1L))
        } finally {
            driver.close()
        }
    }
}
// KUN <--
