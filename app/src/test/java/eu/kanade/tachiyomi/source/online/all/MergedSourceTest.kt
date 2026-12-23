// KUN -->
package eu.kanade.tachiyomi.source.online.all

import android.content.Context
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mihon.app.di.AppGraph
import mihon.core.metro.GraphProvider
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import mihon.domain.source.interactor.UpdateMangaFromRemote
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergeSettings
import tachiyomi.domain.manga.interactor.GetMergedEntriesById
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedEntry
import tachiyomi.domain.source.service.SourceManager
import java.io.IOException

class MergedSourceTest {

    private val source = mockk<Source>()
    private val manga = Manga.create().copy(id = MANGA_ID, source = SOURCE_ID, url = "/entry")

    private val getManga = mockk<GetManga> {
        coEvery { await(MANGA_ID) } returns manga
    }
    private val getMergedEntriesById = mockk<GetMergedEntriesById> {
        coEvery { await(MANGA_ID) } returns listOf(
            MergedEntry(
                id = 1L,
                mergeId = 1L,
                mangaId = MANGA_ID,
                fetchChapterUpdates = true,
                downloadChapters = false,
                chapterPriority = 0,
            ),
        )
    }
    private val getMergeSettings = mockk<GetMergeSettings>()
    private val updateMangaFromRemote = mockk<UpdateMangaFromRemote>()
    private val sourceManager = mockk<SourceManager> {
        coEvery { getOrStub(SOURCE_ID) } returns source
    }
    private val filterChaptersForDownload = mockk<FilterChaptersForDownload>()
    private val downloadManager = mockk<DownloadManager>(relaxed = true)

    private val appGraph = mockk<AppGraph>(relaxed = true) {
        every { getManga } returns this@MergedSourceTest.getManga
        every { getMergedEntriesById } returns this@MergedSourceTest.getMergedEntriesById
        every { getMergeSettings } returns this@MergedSourceTest.getMergeSettings
        every { sourceManager } returns this@MergedSourceTest.sourceManager
        every { updateMangaFromRemote } returns this@MergedSourceTest.updateMangaFromRemote
        every { filterChaptersForDownload } returns this@MergedSourceTest.filterChaptersForDownload
        every { downloadManager } returns this@MergedSourceTest.downloadManager
    }

    private val mergedSource = MergedSource(
        mockk<Context>(moreInterfaces = arrayOf(GraphProvider::class)).also { context ->
            every { context.applicationContext } returns context
            every { (context as GraphProvider<AppGraph>).graph } returns appGraph
        },
    )

    @Test
    fun `an extension's CancellationException while the merge is active fails it as IOException`() =
        runBlocking<Unit> {
            val extensionCancellation = CancellationException("extension timeout")
            coEvery {
                updateMangaFromRemote(any(), any(), any(), any(), any(), any(), any())
            } throws extensionCancellation

            val thrown = shouldThrow<IOException> {
                mergedSource.fetchChaptersAndSync(manga, downloadChapters = false)
            }

            thrown.cause shouldBe extensionCancellation
        }

    @Test
    fun `cancelling the merge propagates CancellationException instead of an IOException`() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        coEvery {
            updateMangaFromRemote(any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            started.complete(Unit)
            delay(Long.MAX_VALUE)
            error("unreachable")
        }
        var failure: Throwable? = null

        val job = launch {
            try {
                mergedSource.fetchChaptersAndSync(manga, downloadChapters = false)
            } catch (e: Throwable) {
                failure = e
            }
        }
        started.await()
        job.cancelAndJoin()

        failure.shouldBeInstanceOf<CancellationException>()
    }

    private companion object {
        const val MANGA_ID = 1L
        const val SOURCE_ID = 2L
    }
}
// KUN <--
