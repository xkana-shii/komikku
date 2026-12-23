package mihon.domain.source.interactor

import android.util.Log
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.spyk
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.repository.MangaRepository

class UpdateMangaFromRemoteTest {

    // A manga whose user has set a custom cover URL: `thumbnailUrl` returns it, `ogThumbnailUrl` is the source's
    private val manga: Manga = spyk(
        Manga.create().copy(id = 1L, source = 2L, url = "/manga/1", ogTitle = "Title", ogThumbnailUrl = SOURCE_URL),
    ).also { every { it.thumbnailUrl } returns CUSTOM_URL }

    private val mangaUpdate = slot<MangaRemoteUpdate>()
    private val mangaRepository = mockk<MangaRepository> {
        coEvery { updateRemote(capture(mangaUpdate)) } returns true
        coEvery { getMangaById(any()) } returns manga
    }
    private val chapterRepository = mockk<ChapterRepository> {
        coEvery { getChapterByMangaId(any(), any()) } returns emptyList()
    }
    private val syncChaptersWithSource = mockk<SyncChaptersWithSource> {
        coEvery { await(any(), any(), any(), any(), any()) } returns emptyList()
    }
    private val coverCache = mockk<CoverCache>(relaxed = true)

    private val updateMangaFromRemote = UpdateMangaFromRemote(
        sourceManager = mockk(),
        chapterRepository = chapterRepository,
        mangaRepository = mangaRepository,
        syncChaptersWithSource = syncChaptersWithSource,
        coverCache = coverCache,
        libraryPreferences = mockk(relaxed = true),
        downloadManager = mockk<DownloadManager>(relaxed = true),
        // KNS -->
        applyPriorityTrackerMetadata = mockk(relaxed = true),
        // KNS <--
    )

    @Test
    fun `toSManga passes the source cover URL, not the custom one`() {
        manga.toSManga().thumbnail_url shouldBe SOURCE_URL
    }

    @Test
    fun `update without details keeps the source cover URL and the cover cache`() = runBlocking<Unit> {
        // The source always returns details now; what the caller asked for decides whether they are saved
        val source = mockk<Source> {
            every { language } returns "en"
            coEvery { getMangaUpdate(any(), any(), true, true) } answers {
                val details = SManga.create().apply {
                    url = manga.url
                    title = "Title"
                    thumbnail_url = NEW_SOURCE_URL
                }
                SMangaUpdate(details, secondArg<List<SChapter>>())
            }
        }

        updateMangaFromRemote(source, manga, updateDetails = false, updateChapters = true).isSuccess shouldBe true

        mangaUpdate.captured.thumbnailUrl shouldBe SOURCE_URL
        mangaUpdate.captured.coverLastModified shouldBe null
        verify(exactly = 0) { coverCache.deleteFromCache(any(), any()) }
    }

    @Test
    fun `update with details stores the new source cover URL`() = runBlocking<Unit> {
        val source = mockk<Source> {
            every { language } returns "en"
            coEvery { getMangaUpdate(any(), any(), true, true) } answers {
                val details = SManga.create().apply {
                    url = manga.url
                    title = "Title"
                    thumbnail_url = NEW_SOURCE_URL
                }
                SMangaUpdate(details, secondArg<List<SChapter>>())
            }
        }

        updateMangaFromRemote(source, manga, updateDetails = true, updateChapters = true).isSuccess shouldBe true

        mangaUpdate.captured.thumbnailUrl shouldBe NEW_SOURCE_URL
    }

    @Test
    fun `an Error from the extension is returned as the failure instead of thrown`() = runBlocking<Unit> {
        // Like an extension calling TODO(). Callers such as adding a title to the library from browse only read the
        // result, so a thrown Error crashed the app.
        val error = NotImplementedError("manga details")
        val source = mockk<Source> {
            coEvery { getMangaUpdate(any(), any(), any(), any()) } throws error
        }

        updateMangaFromRemote(source, manga, updateDetails = true, updateChapters = true).exceptionOrNull() shouldBe error
    }

    // KUN -->
    @Test
    fun `a CancellationException from the extension while active is returned as the failure`() = runBlocking<Unit> {
        // Like an extension's own withTimeout firing while the app's coroutine is still active
        val cancellation = CancellationException("extension timeout")
        val source = mockk<Source> {
            coEvery { getMangaUpdate(any(), any(), any(), any()) } throws cancellation
        }

        updateMangaFromRemote(source, manga, updateDetails = true, updateChapters = true)
            .exceptionOrNull() shouldBe cancellation
    }

    @Test
    fun `a CancellationException from the extension's chapter fetch while active is returned as the failure`() =
        runBlocking<Unit> {
            val cancellation = CancellationException("extension timeout")
            val source = mockk<Source> {
                every { language } returns "en"
                coEvery { getMangaUpdate(any(), any(), any(), any()) } answers {
                    SMangaUpdate(
                        manga = manga.toSManga(),
                        chapters = { throw cancellation },
                    )
                }
            }

            updateMangaFromRemote(source, manga, updateDetails = true, updateChapters = true)
                .exceptionOrNull() shouldBe cancellation
        }

    @Test
    fun `cancelling the call propagates CancellationException instead of returning a failure`() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val source = mockk<Source> {
            coEvery { getMangaUpdate(any(), any(), any(), any()) } coAnswers {
                started.complete(Unit)
                delay(Long.MAX_VALUE)
                error("unreachable")
            }
        }
        mockkStatic(Log::class)
        every { Log.getStackTraceString(any()) } returns ""
        every { Log.println(any(), any(), any()) } returns 0
        try {
            var result: Result<*>? = null

            val job = launch {
                result = updateMangaFromRemote(source, manga, updateDetails = true, updateChapters = true)
            }
            started.await()
            job.cancelAndJoin()

            result shouldBe null
            // The cancellation is rethrown before the catch logs it as a failed update
            verify(exactly = 0) { Log.println(Log.ERROR, any(), any()) }
        } finally {
            unmockkStatic(Log::class)
        }
    }
    // KUN <--

    private companion object {
        const val SOURCE_URL = "https://source.example/cover.jpg"
        const val NEW_SOURCE_URL = "https://source.example/cover-v2.jpg"
        const val CUSTOM_URL = "https://custom.example/my-cover.jpg"
    }
}
