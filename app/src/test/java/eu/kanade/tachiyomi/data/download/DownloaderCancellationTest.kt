// KUN -->
package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.webhook.WebhookNotifier
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import mihon.data.cache.ChapterCache
import nl.adaptivity.xmlutil.serialization.XML
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.track.interactor.GetTracks

/**
 * Guards download failure classification after Komikku's extension-cancellation compatibility
 * change: an extension's own `CancellationException` fails the chapter/page (or is contained), while
 * cancelling the downloader itself still cancels the job without reporting an error.
 */
class DownloaderCancellationTest {

    private class Env {
        val source = mockk<HttpSource>(relaxed = true)
        val chapterCache = mockk<ChapterCache>(relaxed = true)
        val notifier = mockk<DownloadNotifier>(relaxed = true)
        val errorReported = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        val manga = Manga.create().copy(id = MANGA_ID, source = SOURCE_ID, ogTitle = "Manga")
        val chapter = Chapter.create().copy(
            id = CHAPTER_ID,
            mangaId = MANGA_ID,
            name = "Chapter $CHAPTER_ID",
            url = "https://example.org/$CHAPTER_ID",
        )
        val download = Download(source, manga, chapter)

        val store = mockk<DownloadStore>(relaxed = true)

        val downloader: Downloader

        init {
            every { source.id } returns SOURCE_ID

            val storageRoot = mockk<UniFile>(relaxed = true)
            val sourceDir = mockk<UniFile>(relaxed = true)
            val mangaDir = mockk<UniFile>(relaxed = true)
            val tmpDir = mockk<UniFile>(relaxed = true)
            val tmpFile = mockk<UniFile>(relaxed = true)
            every { tmpFile.length() } returns 0L
            every { tmpDir.findFile(any()) } returns null
            every { tmpDir.createFile(any()) } returns tmpFile
            every { tmpDir.listFiles() } returns emptyArray()
            every { mangaDir.findFile(any()) } returns null
            every { mangaDir.createDirectory(any()) } returns tmpDir
            every { mangaDir.uri } returns mockk(relaxed = true)
            every { storageRoot.createDirectory(any()) } returns sourceDir
            every { sourceDir.createDirectory(any()) } returns mangaDir

            val storageManager = mockk<StorageManager>(relaxed = true)
            every { storageManager.getDownloadsDirectory() } returns storageRoot
            val sourcePreferences = SourcePreferences(InMemoryPreferenceStore()).also {
                it.dataSaverDownloader.set(false)
            }
            val provider = DownloadProvider(
                context = mockk<Context>(relaxed = true),
                storageManager = storageManager,
                libraryPreferences = LibraryPreferences(InMemoryPreferenceStore()),
                downloadPreferences = DownloadPreferences(InMemoryPreferenceStore()),
            )

            every { notifier.onError(any(), any(), any(), any()) } answers {
                errorReported.complete(Unit)
            }
            coEvery { store.restore() } returns
                DownloadStore.RestoreResult(listOf(download), setOf(CHAPTER_ID.toString()), emptySet())

            downloader = Downloader(
                scope = scope,
                context = mockk<Context>(relaxed = true),
                provider = provider,
                cache = mockk<DownloadCache>(relaxed = true),
                sourceManager = mockk<SourceManager>(relaxed = true),
                chapterCache = chapterCache,
                downloadPreferences = DownloadPreferences(InMemoryPreferenceStore()),
                xml = mockk<XML>(relaxed = true),
                getCategories = mockk<GetCategories>(relaxed = true),
                getTracks = mockk<GetTracks>(relaxed = true),
                store = store,
                notifier = notifier,
                sourcePreferences = sourcePreferences,
                // KNS -->
                webhookNotifier = mockk<WebhookNotifier>(relaxed = true),
                // KNS <--
            )
        }

        suspend fun start(): Boolean {
            downloader.awaitRestore()
            return downloader.start()
        }

        fun close() {
            scope.cancel()
        }
    }

    @Test
    fun `an extension CancellationException in the page list fails the chapter instead of cancelling it`() =
        runBlocking<Unit> {
            val env = Env()
            coEvery { env.source.getPageList(any()) } throws CancellationException("extension timed out")
            try {
                env.start() shouldBe true

                withTimeout(2_000) {
                    env.download.statusFlow.first { it == Download.State.ERROR }
                }
                withTimeout(2_000) { env.errorReported.await() }
                withTimeout(2_000) {
                    while (env.downloader.isRunning) delay(10)
                }

                env.download.status shouldBe Download.State.ERROR
                verify {
                    env.notifier.onError(
                        "extension timed out",
                        env.download.chapter.name,
                        env.download.manga.title,
                        env.download.manga.id,
                    )
                }
            } finally {
                env.close()
            }
        }

    @Test
    fun `a CancellationException thrown while preparing a page fails that page`() = runBlocking<Unit> {
        val env = Env()
        coEvery { env.source.getPageList(any()) } returns
            listOf(Page("https://example.org/1", "https://example.org/1.jpg"))
        coEvery { env.chapterCache.openImage(any()) } throws CancellationException("extension cancelled page")
        try {
            env.start() shouldBe true

            withTimeout(2_000) { env.errorReported.await() }
            withTimeout(2_000) {
                env.download.statusFlow.first { it == Download.State.ERROR }
            }

            (env.download.pages!!.single().status is Page.State.Error) shouldBe true
            env.download.status shouldBe Download.State.ERROR
        } finally {
            env.close()
        }
    }

    @Test
    fun `an extension CancellationException from getImageUrl fails the page`() = runBlocking<Unit> {
        val env = Env()
        coEvery { env.source.getPageList(any()) } returns listOf(Page("https://example.org/1"))
        coEvery { env.source.getImageUrl(any()) } throws CancellationException("extension url failed")
        try {
            env.start() shouldBe true

            withTimeout(2_000) {
                env.download.statusFlow.first { it == Download.State.ERROR }
            }
            val page = env.download.pages!!.single()
            (page.status is Page.State.Error) shouldBe true
            env.download.status shouldBe Download.State.ERROR
        } finally {
            env.close()
        }
    }

    @Test
    fun `stopping the downloader while getImageUrl runs does not mark the page as an error`() = runBlocking<Unit> {
        val env = Env()
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        coEvery { env.source.getPageList(any()) } returns listOf(Page("https://example.org/1"))
        coEvery { env.source.getImageUrl(any()) } coAnswers {
            entered.complete(Unit)
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                cancelled.complete(Unit)
                throw e
            }
        }
        try {
            env.start() shouldBe true
            withTimeout(2_000) { entered.await() }
            val page = env.download.pages!!.single()
            page.status shouldBe Page.State.LoadPage

            env.downloader.stop()
            withTimeout(2_000) { cancelled.await() }

            withTimeoutOrNull(300) { page.statusFlow.first { it is Page.State.Error } } shouldBe null
            (page.status is Page.State.Error) shouldBe false
            coVerify(exactly = 0) { env.notifier.onError(any(), any(), any(), any()) }
        } finally {
            env.close()
        }
    }

    @Test
    fun `stopping the downloader during the page list cancels silently, not as a chapter error`() = runBlocking<Unit> {
        val env = Env()
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        coEvery { env.source.getPageList(any()) } coAnswers {
            entered.complete(Unit)
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                cancelled.complete(Unit)
                throw e
            }
        }
        try {
            env.start() shouldBe true
            withTimeout(2_000) { entered.await() }

            env.downloader.stop()
            withTimeout(2_000) { cancelled.await() }

            withTimeoutOrNull(300) { env.errorReported.await() } shouldBe null
            env.download.status shouldBe Download.State.QUEUE
            coVerify(exactly = 0) { env.notifier.onError(any(), any(), any(), any()) }
        } finally {
            env.close()
        }
    }

    @Test
    fun `stopping the downloader while an image is loading is not reported as a page error`() = runBlocking<Unit> {
        val env = Env()
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        coEvery { env.source.getPageList(any()) } returns
            listOf(Page("https://example.org/1", "https://example.org/1.jpg"))
        coEvery { env.chapterCache.openImage(any()) } returns null
        coEvery { env.source.getImage(any(), any()) } coAnswers {
            entered.complete(Unit)
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                cancelled.complete(Unit)
                throw e
            }
        }
        try {
            env.start() shouldBe true
            withTimeout(2_000) { entered.await() }
            val page = env.download.pages!!.single()
            page.status shouldBe Page.State.DownloadImage

            env.downloader.stop()
            withTimeout(2_000) { cancelled.await() }

            withTimeoutOrNull(300) { env.errorReported.await() } shouldBe null
            (page.status is Page.State.Error) shouldBe false
            coVerify(exactly = 0) { env.notifier.onError(any(), any(), any(), any()) }
        } finally {
            env.close()
        }
    }

    private companion object {
        const val SOURCE_ID = 7L
        const val MANGA_ID = 1L
        const val CHAPTER_ID = 11L
    }
}
// KUN <--
