// KUN -->
package tachiyomi.domain.chapter.interactor

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import mihon.core.common.MangaOrdinal
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterSummary

/**
 * The latest chapter of a migration candidate: a lettered chapter comes after the plain one, and an
 * entry without chapter numbers falls back to its volumes.
 */
class GetChapterSummaryByMangaIdTest {

    @Test
    fun `a lettered chapter outranks the plain number before it`() = runTest {
        val summary = summaryOf(chapter("10"), chapter("10a"), chapter(null))

        summary.latestChapter?.number shouldBe MangaOrdinal.parse("10a")
        summary.chapterCount shouldBe 3L
    }

    @Test
    fun `the latest volume is used when no chapter has a number`() = runTest {
        summaryOf(chapter(null, "1"), chapter(null, "2")).latestChapter?.volume shouldBe MangaOrdinal.parse("2")
    }

    @Test
    fun `a summary with no recognizable number is null`() = runTest {
        val summary = summaryOf(chapter(null), chapter(null))

        summary.latestChapter shouldBe null
        summary.chapterCount shouldBe 2L
    }

    private suspend fun summaryOf(vararg chapters: Chapter): ChapterSummary =
        GetChapterSummaryByMangaId(mockk { coEvery { getChapterByMangaId(1, any()) } returns chapters.toList() })
            .await(1)

    private fun chapter(number: String?, volume: String? = null) = Chapter.create().copy(
        number = number?.let(MangaOrdinal::parse),
        volume = volume?.let(MangaOrdinal::parse),
    )
}
// KUN <--
