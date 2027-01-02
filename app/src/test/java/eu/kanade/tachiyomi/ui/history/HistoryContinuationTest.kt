package eu.kanade.tachiyomi.ui.history

import eu.kanade.domain.chapter.interactor.GetFirstReadableChapter
import eu.kanade.tachiyomi.data.download.DownloadManager
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import mihon.core.common.MangaOrdinal
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ContentAccess
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaCover
import kotlin.time.Instant

// KNS -->
class HistoryContinuationTest {
    private val getNextChapters = mockk<GetNextChapters>()
    private val getManga = mockk<GetManga> {
        coEvery { await(any<Long>()) } answers { Manga.create().copy(id = firstArg(), ogTitle = "Title") }
    }
    private val downloadedChapterIds = mutableSetOf<Long>()
    private val downloadManager = mockk<DownloadManager> {
        every { isChapterReadable(any(), any()) } answers {
            val chapter = firstArg<Chapter>()
            // Downloads are looked up under the chapter's own entry
            chapter.id in downloadedChapterIds && secondArg<Manga>().id == chapter.mangaId
        }
    }
    private val subject = HistoryContinuation(getNextChapters, GetFirstReadableChapter(getManga, downloadManager))

    @Test
    fun `an unfinished latest chapter is resumed`() = runTest {
        coEvery { getNextChapters.await(1, 10, false) } returns listOf(chapter(10, 1, read = false))
        subject.find(listOf(entry(1, 10, read = false, unread = 3)))?.id shouldBe 10L
    }

    @Test
    fun `finished manga are passed over without a chapter query`() = runTest {
        coEvery { getNextChapters.await(2, 20, false) } returns listOf(chapter(21, 2, read = false))
        val history = listOf(entry(1, 10, read = true, unread = 0), entry(2, 20, read = true, unread = 1))

        subject.find(history)?.id shouldBe 21L
        coVerify(exactly = 0) { getNextChapters.await(1, any<Long>(), any()) }
    }

    @Test
    fun `read chapters are never reopened and the walk goes on`() = runTest {
        // Manga 1 counts an unread chapter, but it sits before the last read one.
        coEvery { getNextChapters.await(1, 10, false) } returns listOf(chapter(11, 1, read = true))
        coEvery { getNextChapters.await(2, 20, false) } returns listOf(chapter(22, 2, read = false))
        val history = listOf(entry(1, 10, read = true, unread = 1), entry(2, 20, read = true, unread = 1))

        subject.find(history)?.id shouldBe 22L
    }

    @Test
    fun `the walk goes past any former limit and stops at the first hit`() = runTest {
        val history = (1L..500L).map { entry(it, it * 10, read = true, unread = 1) }
        coEvery { getNextChapters.await(any<Long>(), any<Long>(), false) } returns emptyList()
        coEvery { getNextChapters.await(300, 3000, false) } returns listOf(chapter(3001, 300, read = false))

        subject.find(history)?.id shouldBe 3001L
        coVerify(exactly = 0) { getNextChapters.await(301, any<Long>(), any()) }
    }

    @Test
    fun `chapters that are still locked are passed over unless downloaded`() = runTest {
        val locked = chapter(11, 1, read = false).copy(contentAccess = ContentAccess.Locked)
        // From another member of a merged entry
        val lockedToo = chapter(12, 3, read = false).copy(contentAccess = ContentAccess.Locked)
        coEvery { getNextChapters.await(1, 10, false) } returns listOf(locked, lockedToo)
        coEvery { getNextChapters.await(2, 20, false) } returns listOf(chapter(21, 2, read = false))
        val history = listOf(entry(1, 10, read = true, unread = 2), entry(2, 20, read = true, unread = 1))

        subject.find(history)?.id shouldBe 21L
        downloadedChapterIds += 12
        subject.find(history)?.id shouldBe 12L
    }

    @Test
    fun `nothing left anywhere opens nothing`() = runTest {
        coEvery { getNextChapters.await(any<Long>(), any<Long>(), false) } returns emptyList()
        subject.find(listOf(entry(1, 10, read = true, unread = 2))) shouldBe null
        subject.find(emptyList()) shouldBe null
    }

    @Test
    fun `a manga that fails to load does not stop the walk`() = runTest {
        coEvery { getNextChapters.await(1, 10, false) } throws IllegalStateException()
        coEvery { getNextChapters.await(2, 20, false) } returns listOf(chapter(20, 2, read = false))
        val history = listOf(entry(1, 10, read = false, unread = 1), entry(2, 20, read = false, unread = 1))
        subject.find(history)?.id shouldBe 20L
    }

    private fun chapter(id: Long, mangaId: Long, read: Boolean) =
        Chapter.create().copy(id = id, mangaId = mangaId, read = read)

    private fun entry(mangaId: Long, chapterId: Long, read: Boolean, unread: Long) = HistoryWithRelations(
        contentAccess = ContentAccess.Open,
        id = chapterId,
        chapterId = chapterId,
        mangaId = mangaId,
        ogTitle = "M",
        chapterVolume = null,
        chapterNumber = MangaOrdinal.of(1.0),
        chapterLanguage = null,
        read = read,
        lastPageRead = 0,
        totalCountCalculated = 10,
        readCountCalculated = 10 - unread,
        readAt = Instant.fromEpochMilliseconds(0),
        readDuration = 0,
        coverData = MangaCover(mangaId, 0, true, null, null, null),
    )
}
// KNS <--
