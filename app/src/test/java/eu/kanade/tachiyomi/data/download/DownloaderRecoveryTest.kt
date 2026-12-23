// KUN -->
package eu.kanade.tachiyomi.data.download

import android.content.Context
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.webhook.WebhookNotifier
import eu.kanade.tachiyomi.source.online.HttpSource
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import mihon.data.cache.ChapterCache
import nl.adaptivity.xmlutil.serialization.XML
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Guards the cold-start restore path: `start()` waits for the persisted queue, the restored queue is
 * installed before its store keys are committed, unresolved entries retry, and a queue made of
 * restored downloads still auto-starts while a previously started/stopped one does not.
 */
class DownloaderRecoveryTest {

    private fun download(source: HttpSource, chapterId: Long = CHAPTER_ID): Download {
        val manga = Manga.create().copy(id = MANGA_ID, source = SOURCE_ID, ogTitle = "Manga")
        val chapter = Chapter.create().copy(
            id = chapterId,
            mangaId = MANGA_ID,
            name = "Chapter $chapterId",
            url = "https://example.org/$chapterId",
        )
        return Download(source, manga, chapter)
    }

    private fun httpSource(): HttpSource = mockk<HttpSource>(relaxed = true).also {
        every { it.id } returns SOURCE_ID
    }

    private fun downloader(
        store: DownloadStore,
        scope: CoroutineScope,
        provider: DownloadProvider = mockk(relaxed = true),
        sourceManager: SourceManager = mockk(relaxed = true),
    ) = Downloader(
        scope = scope,
        context = mockk<Context>(relaxed = true),
        provider = provider,
        cache = mockk<DownloadCache>(relaxed = true),
        sourceManager = sourceManager,
        chapterCache = mockk<ChapterCache>(relaxed = true),
        downloadPreferences = DownloadPreferences(InMemoryPreferenceStore()),
        xml = mockk<XML>(relaxed = true),
        getCategories = mockk<GetCategories>(relaxed = true),
        getTracks = mockk<GetTracks>(relaxed = true),
        store = store,
        notifier = mockk<DownloadNotifier>(relaxed = true),
        sourcePreferences = mockk<SourcePreferences>(relaxed = true),
        // KNS -->
        webhookNotifier = mockk<WebhookNotifier>(relaxed = true),
        // KNS <--
    )

    @Test
    fun `start waits for the persisted queue restore before starting it`() = runBlocking<Unit> {
        val restoreEntered = CompletableDeferred<Unit>()
        val releaseRestore = CompletableDeferred<Unit>()
        val source = httpSource()
        val restored = download(source)
        val store = mockk<DownloadStore>(relaxed = true)
        coEvery { store.restore() } coAnswers {
            restoreEntered.complete(Unit)
            releaseRestore.await()
            DownloadStore.RestoreResult(listOf(restored), setOf(CHAPTER_ID.toString()), emptySet())
        }
        val provider = mockk<DownloadProvider>(relaxed = true)
        val chapterGate = CompletableDeferred<Unit>()
        coEvery { provider.getMangaDir(any(), any()) } coAnswers {
            chapterGate.await()
            Result.failure(IOException("stopped"))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val downloader = downloader(store, scope, provider)
        try {
            restoreEntered.await()
            val startResult = async { downloader.start() }

            // While the restore hangs, start must not conclude that the queue is empty.
            delay(100)
            startResult.isCompleted shouldBe false
            downloader.queueState.value.shouldBeEmpty()

            releaseRestore.complete(Unit)
            startResult.await() shouldBe true
            withTimeout(2_000) {
                downloader.queueState.first { it.any { d -> d.chapter.id == CHAPTER_ID } }
            }
            downloader.isRunning shouldBe true
            downloader.queueState.value.map { it.chapter.id } shouldBe listOf(CHAPTER_ID)
        } finally {
            downloader.stop()
            chapterGate.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `restore retries entries left unresolved by a failed read`() = runBlocking<Unit> {
        val source = httpSource()
        val restored = download(source)
        var attempts = 0
        val store = mockk<DownloadStore>(relaxed = true)
        coEvery { store.restore() } answers {
            if (attempts++ == 0) {
                DownloadStore.RestoreResult(emptyList(), emptySet(), setOf(CHAPTER_ID.toString()))
            } else {
                DownloadStore.RestoreResult(listOf(restored), setOf(CHAPTER_ID.toString()), emptySet())
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val downloader = downloader(store, scope)
        try {
            downloader.awaitRestore()

            downloader.queueState.value.map { it.chapter.id } shouldBe listOf(CHAPTER_ID)
            verify(exactly = 2) { store.commitRestored(any(), any()) }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a restored queue auto-starts on new chapters until a run has started`() = runBlocking<Unit> {
        val source = httpSource()
        val restored = download(source)
        val store = mockk<DownloadStore>(relaxed = true)
        coEvery { store.restore() } returns
            DownloadStore.RestoreResult(listOf(restored), setOf(CHAPTER_ID.toString()), emptySet())
        val provider = mockk<DownloadProvider>(relaxed = true)
        coEvery { provider.findDownloadedChapterIds(any(), any(), any()) } returns emptySet()
        val chapterGate = CompletableDeferred<Unit>()
        coEvery { provider.getMangaDir(any(), any()) } coAnswers {
            chapterGate.await()
            Result.failure(IOException("stopped"))
        }
        val sourceManager = mockk<SourceManager>(relaxed = true)
        coEvery { sourceManager.get(SOURCE_ID) } returns source
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val downloader = downloader(store, scope, provider, sourceManager)
        try {
            downloader.awaitRestore()
            val newChapter = Chapter.create().copy(
                id = NEW_CHAPTER_ID,
                mangaId = MANGA_ID,
                name = "New chapter",
                url = "https://example.org/new",
            )

            // Before any run started in this process, adding to the restored queue must ask for start.
            downloader.queueChapters(restored.manga, listOf(newChapter), autoStart = true) shouldBe true
            downloader.queueState.value.map { it.chapter.id } shouldBe listOf(CHAPTER_ID, NEW_CHAPTER_ID)

            // Once a run has started and been paused/stopped, the original rule is preserved.
            downloader.start() shouldBe true
            downloader.stop()
            val another = newChapter.copy(id = ANOTHER_CHAPTER_ID, url = "https://example.org/another")
            downloader.queueChapters(restored.manga, listOf(another), autoStart = true) shouldBe false
        } finally {
            chapterGate.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `updateQueue replaces only the live queue through the store`() = runBlocking<Unit> {
        val source = httpSource()
        val restored = download(source)
        val added = download(source, NEW_CHAPTER_ID)
        val store = mockk<DownloadStore>(relaxed = true)
        coEvery { store.restore() } returns
            DownloadStore.RestoreResult(listOf(restored), setOf(CHAPTER_ID.toString()), emptySet())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val downloader = downloader(store, scope)
        try {
            downloader.awaitRestore()

            downloader.updateQueue { listOf(added, restored) }

            verify(exactly = 1) {
                store.replaceQueue(
                    match { it.map { d -> d.chapter.id } == listOf(CHAPTER_ID) },
                    match { it.map { d -> d.chapter.id } == listOf(NEW_CHAPTER_ID, CHAPTER_ID) },
                )
            }
            verify(exactly = 0) { store.clear() }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `queueChapters waits for restore commit so a handled key is not deleted`() = runBlocking<Unit> {
        val source = httpSource()
        val queued = download(source, NEW_CHAPTER_ID)
        val store = mockk<DownloadStore>(relaxed = true)
        val persisted = mutableMapOf(NEW_CHAPTER_ID.toString() to "old")
        val commitEntered = CountDownLatch(1)
        val releaseCommit = CountDownLatch(1)
        coEvery { store.restore() } returns
            DownloadStore.RestoreResult(emptyList(), setOf(NEW_CHAPTER_ID.toString()), emptySet())
        every { store.addAll(any()) } answers {
            firstArg<List<Download>>().forEach { persisted[it.chapter.id.toString()] = "new" }
        }
        every { store.commitRestored(any(), any()) } answers {
            val restored = firstArg<DownloadStore.RestoreResult>()
            val keptKeys = secondArg<List<Download>>().mapTo(HashSet()) { it.chapter.id.toString() }
            commitEntered.countDown()
            releaseCommit.await(2, TimeUnit.SECONDS)
            restored.handledKeys.filterNot { it in keptKeys }.forEach { persisted.remove(it) }
        }
        val provider = mockk<DownloadProvider>(relaxed = true)
        coEvery { provider.findDownloadedChapterIds(any(), any(), any()) } returns emptySet()
        val sourceManager = mockk<SourceManager>(relaxed = true)
        coEvery { sourceManager.get(SOURCE_ID) } returns source
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val downloader = downloader(store, scope, provider, sourceManager)
        try {
            commitEntered.await(2, TimeUnit.SECONDS) shouldBe true
            val queueResult = async(Dispatchers.Default) {
                downloader.queueChapters(queued.manga, listOf(queued.chapter), autoStart = false)
            }

            // While the restore commit holds the queue lock, queueing must wait; otherwise the
            // commit's stale `kept` snapshot deletes the newly persisted key.
            delay(100)
            queueResult.isCompleted shouldBe false
            releaseCommit.countDown()
            queueResult.await() shouldBe false
            persisted.keys shouldBe setOf(NEW_CHAPTER_ID.toString())
        } finally {
            releaseCommit.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `a handoff timeout marks the start deferred and user stop clears it`() = runBlocking<Unit> {
        val source = httpSource()
        val restored = download(source)
        val store = mockk<DownloadStore>(relaxed = true)
        coEvery { store.restore() } returns
            DownloadStore.RestoreResult(listOf(restored), setOf(CHAPTER_ID.toString()), emptySet())
        val provider = mockk<DownloadProvider>(relaxed = true)
        val firstEntered = CompletableDeferred<Unit>()
        val stuck = CompletableDeferred<Unit>()
        coEvery { provider.getMangaDir(any(), any()) } coAnswers {
            firstEntered.complete(Unit)
            withContext(NonCancellable) { stuck.await() }
            Result.failure(IOException("stopped"))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val downloader = downloader(store, scope, provider).also {
            it.runHandoff = DownloaderRunHandoff(100.milliseconds)
        }
        try {
            downloader.awaitRestore()
            downloader.start() shouldBe true
            withTimeout(2_000) { firstEntered.await() }

            // The first run is stuck in a non-cancellable page call; a second start waits only the
            // handoff timeout and marks the start deferred instead of silently stranding QUEUE.
            downloader.stop()
            downloader.start() shouldBe true
            withTimeout(2_000) {
                while (!downloader.isStartDeferred) delay(10)
            }
            downloader.isStartDeferred shouldBe true

            downloader.stop()
            downloader.isStartDeferred shouldBe false
        } finally {
            stuck.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `the handoff bounds a run whose predecessor never finishes and recovers afterwards`() = runTest {
        val handoff = DownloaderRunHandoff(1.seconds)
        val gate = CompletableDeferred<Unit>()
        val first = launch {
            handoff.withRun {
                withContext(NonCancellable) { gate.await() }
            }
        }
        runCurrent()
        first.cancel()

        var secondInvoked = false
        val second = async { handoff.withRun { secondInvoked = true } }
        runCurrent()
        advanceTimeBy(1.seconds + 1.milliseconds)
        runCurrent()

        // Bounded: the stuck previous run must not block this start indefinitely, and the new body
        // must not overlap the page-writing predecessor.
        second.await() shouldBe null
        secondInvoked shouldBe false
        first.isCompleted shouldBe false

        gate.complete(Unit)
        runCurrent()
        first.isCompleted shouldBe true
        handoff.withRun { secondInvoked = true } shouldBe Unit
        secondInvoked shouldBe true
    }

    @Test
    fun `start recovers persisted entries after the initial restore retries are exhausted`() = runBlocking<Unit> {
        val source = httpSource()
        val restored = download(source)
        var attempts = 0
        val store = mockk<DownloadStore>(relaxed = true)
        coEvery { store.restore() } answers {
            attempts++
            if (attempts <= 4) {
                DownloadStore.RestoreResult(emptyList(), emptySet(), setOf(CHAPTER_ID.toString()))
            } else {
                DownloadStore.RestoreResult(listOf(restored), setOf(CHAPTER_ID.toString()), emptySet())
            }
        }
        val provider = mockk<DownloadProvider>(relaxed = true)
        coEvery { provider.getMangaDir(any(), any()) } returns Result.failure(IOException("stopped"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val downloader = downloader(store, scope, provider)
        try {
            downloader.awaitRestore()

            // The old bounded loop gave up after four attempts / ~300 ms and never retried in-process.
            attempts shouldBe 4
            downloader.isRestorePending shouldBe true
            downloader.queueState.value.shouldBeEmpty()

            downloader.start() shouldBe true
            attempts shouldBe 5
            downloader.isRestorePending shouldBe false
            downloader.queueState.value.map { it.chapter.id } shouldBe listOf(CHAPTER_ID)
        } finally {
            downloader.stop()
            scope.cancel()
        }
    }

    @Test
    fun `a chapter queued while restore resolves keeps restored order live and persisted`() = runBlocking<Unit> {
        val source = httpSource()
        val manga = Manga.create().copy(id = MANGA_ID, source = SOURCE_ID, ogTitle = "Manga")
        val first = Chapter.create().copy(
            id = CHAPTER_ID,
            mangaId = MANGA_ID,
            name = "Old 1",
            url = "https://example.org/$CHAPTER_ID",
        )
        val second = Chapter.create().copy(
            id = OLD_CHAPTER_2_ID,
            mangaId = MANGA_ID,
            name = "Old 2",
            url = "https://example.org/$OLD_CHAPTER_2_ID",
        )
        val queued = Chapter.create().copy(
            id = NEW_CHAPTER_ID,
            mangaId = MANGA_ID,
            name = "New",
            url = "https://example.org/$NEW_CHAPTER_ID",
        )

        for (restoreFirst in listOf(true, false)) {
            val preferences = FakeSharedPreferences()
            val context = mockk<Context>(relaxed = true).also {
                every { it.getSharedPreferences(any<String>(), any()) } returns preferences
                every { it.applicationContext } returns it
            }
            val sourceManager = mockk<SourceManager>(relaxed = true)
            coEvery { sourceManager.get(SOURCE_ID) } returns source
            val restoreEntered = CompletableDeferred<Unit>()
            val releaseRestore = CompletableDeferred<Unit>()
            val mangaRepository = mockk<MangaRepository>(relaxed = true)
            coEvery { mangaRepository.getMangaByIdOrNull(MANGA_ID) } coAnswers {
                if (!restoreFirst) {
                    restoreEntered.complete(Unit)
                    releaseRestore.await()
                }
                manga
            }
            val chapterRepository = mockk<ChapterRepository>(relaxed = true)
            coEvery { chapterRepository.getChapterById(CHAPTER_ID) } returns first
            coEvery { chapterRepository.getChapterById(OLD_CHAPTER_2_ID) } returns second
            coEvery { chapterRepository.getChapterById(NEW_CHAPTER_ID) } returns queued
            fun newStore() = DownloadStore(
                context = context,
                sourceManager = sourceManager,
                json = Json.Default,
                mangaRepository = mangaRepository,
                chapterRepository = chapterRepository,
            )
            val seed = newStore()
            seed.clear()
            seed.addAll(listOf(Download(source, manga, first), Download(source, manga, second)))

            val provider = mockk<DownloadProvider>(relaxed = true)
            coEvery { provider.findDownloadedChapterIds(any(), any(), any()) } returns emptySet()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val downloader = downloader(newStore(), scope, provider, sourceManager)
            try {
                if (restoreFirst) {
                    downloader.awaitRestore()
                    downloader.queueChapters(manga, listOf(queued), autoStart = false) shouldBe false
                } else {
                    withTimeout(2_000) { restoreEntered.await() }
                    downloader.queueChapters(manga, listOf(queued), autoStart = false) shouldBe false
                    releaseRestore.complete(Unit)
                    downloader.awaitRestore()
                }

                val live = downloader.queueState.value.map { it.chapter.id }
                val persisted = newStore().restore().downloads.map { it.chapter.id }
                // The old install appended restored entries after the freshly queued chapter,
                // flipping live and persisted order on the next cold start.
                live shouldBe listOf(CHAPTER_ID, OLD_CHAPTER_2_ID, NEW_CHAPTER_ID)
                persisted shouldBe live
            } finally {
                releaseRestore.complete(Unit)
                scope.cancel()
            }
        }
    }

    @Test
    fun `cancelling a run while it waits for a stuck predecessor returns promptly`() = runTest {
        val handoff = DownloaderRunHandoff(10.seconds)
        val gate = CompletableDeferred<Unit>()
        val first = launch {
            handoff.withRun {
                withContext(NonCancellable) { gate.await() }
            }
        }
        runCurrent()

        var secondInvoked = false
        val second = launch { handoff.withRun { secondInvoked = true } }
        runCurrent()
        second.cancel()
        runCurrent()

        // The old NonCancellable join kept this cancellation hanging until the predecessor finished.
        second.isCompleted shouldBe true
        second.isCancelled shouldBe true
        secondInvoked shouldBe false

        gate.complete(Unit)
        runCurrent()
        first.isCompleted shouldBe true
        handoff.withRun { secondInvoked = true } shouldBe Unit
        secondInvoked shouldBe true
    }

    private companion object {
        const val SOURCE_ID = 7L
        const val MANGA_ID = 1L
        const val CHAPTER_ID = 11L
        const val OLD_CHAPTER_2_ID = 15L
        const val NEW_CHAPTER_ID = 12L
        const val ANOTHER_CHAPTER_ID = 13L
    }
}
// KUN <--
