// KUN -->
package mihon.domain.migration.usecases

import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mihon.core.common.MangaOrdinal
import mihon.domain.source.interactor.UpdateMangaFromRemote
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.UpsertTrack
import kotlin.time.Instant

class MigrateMangaUseCaseTest {

    private val current = Manga.create().copy(id = 1L, source = CURRENT_SOURCE_ID, url = "/current")
    private val target = Manga.create().copy(id = 2L, source = TARGET_SOURCE_ID, url = "/target")

    private val updateMangaFromRemote = mockk<UpdateMangaFromRemote>()
    private val sourceManager = mockk<SourceManager> {
        coEvery { get(CURRENT_SOURCE_ID) } returns mockk<Source>()
        coEvery { get(TARGET_SOURCE_ID) } returns mockk<Source>()
    }

    private val useCase = MigrateMangaUseCase(
        scope = mockk<CoroutineScope>(relaxed = true),
        sourcePreferences = mockk<SourcePreferences>(relaxed = true),
        trackerManager = mockk<TrackerManager>(relaxed = true),
        sourceManager = sourceManager,
        downloadManager = mockk<DownloadManager>(relaxed = true),
        updateManga = mockk<UpdateManga>(relaxed = true),
        getChaptersByMangaId = mockk<GetChaptersByMangaId>(relaxed = true),
        updateChapter = mockk<UpdateChapter>(relaxed = true),
        getCategories = mockk<GetCategories>(relaxed = true),
        setMangaCategories = mockk<SetMangaCategories>(relaxed = true),
        getTracks = mockk<GetTracks>(relaxed = true),
        upsertTrack = mockk<UpsertTrack>(relaxed = true),
        coverCache = mockk<CoverCache>(relaxed = true),
        setMangaUserInfo = mockk(relaxed = true),
        getIncludedLanguages = mockk(relaxed = true),
        setIncludedLanguages = mockk(relaxed = true),
        updateMangaFromRemote = updateMangaFromRemote,
        getHistory = mockk<GetHistory>(relaxed = true),
        upsertHistory = mockk<UpsertHistory>(relaxed = true),
    )

    @Test
    fun `an extension's CancellationException while active is swallowed like any other failure`() = runBlocking<Unit> {
        val cancellation = CancellationException("extension timeout")
        coEvery {
            updateMangaFromRemote(any<Manga>(), any(), any(), any(), any(), any())
        } returns Result.failure(cancellation)

        useCase.invoke(current, target, replace = false, presetFlags = emptySet())
    }

    @Test
    fun `cancelling the migration propagates CancellationException`() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        coEvery {
            updateMangaFromRemote(any<Manga>(), any(), any(), any(), any(), any())
        } coAnswers {
            started.complete(Unit)
            delay(Long.MAX_VALUE)
            error("unreachable")
        }
        var failure: Throwable? = null

        val job = launch {
            try {
                useCase.invoke(current, target, replace = false, presetFlags = emptySet())
            } catch (e: Throwable) {
                failure = e
            }
        }
        started.await()
        job.cancelAndJoin()

        failure.shouldBeInstanceOf<CancellationException>()
    }

    @Test
    fun `migrates read state, bookmarks and fetch dates for volume-only series`() {
        val fetched = Instant.fromEpochMilliseconds(1_000)
        val prev = listOf(
            chapter(id = 1, volume = "1", read = true, bookmark = true, dateFetch = fetched),
            chapter(id = 2, volume = "2", read = true),
            chapter(id = 3, volume = "3", read = false, bookmark = true),
        )
        val target = listOf(
            chapter(id = 11, volume = "1"),
            chapter(id = 12, volume = "2"),
            chapter(id = 13, volume = "3"),
            chapter(id = 14, volume = "4"),
        )

        val updates = migrateChapters(prev, target).associateBy { it.id }

        updates.keys shouldContainExactlyInAnyOrder setOf(11L, 12L, 13L)
        updates[11L]?.read shouldBe true
        updates[11L]?.bookmark shouldBe true
        updates[11L]?.dateFetch shouldBe fetched
        updates[12L]?.read shouldBe true
        updates[13L]?.read shouldBe false
        updates[13L]?.bookmark shouldBe true
    }

    @Test
    fun `migrates read state from volume-only entry to volumed chapters`() {
        val prev = listOf(
            chapter(id = 1, volume = "1", read = true),
            chapter(id = 2, volume = "2", read = false),
        )
        val target = listOf(
            chapter(id = 11, volume = "1", number = "1"),
            chapter(id = 12, volume = "1", number = "5"),
            chapter(id = 13, volume = "2", number = "6"),
        )

        val updates = migrateChapters(prev, target).associateBy { it.id }

        updates[11L]?.read shouldBe true
        updates[12L]?.read shouldBe true
        updates[13L]?.read shouldBe null
    }

    @Test
    fun `does not mark partially read volume as read when migrating to volume-only entry`() {
        val prev = listOf(
            chapter(id = 1, volume = "1", number = "1", read = true),
            chapter(id = 2, volume = "2", number = "2", read = true),
            chapter(id = 3, volume = "2", number = "3", read = false),
        )
        val target = listOf(
            chapter(id = 11, volume = "1"),
            chapter(id = 12, volume = "2"),
            chapter(id = 13, volume = "3"),
        )

        val updates = migrateChapters(prev, target).associateBy { it.id }

        updates[11L]?.read shouldBe true
        updates[12L]?.read shouldBe null
        updates[13L]?.read shouldBe null
    }

    @Test
    fun `migrates whole volumes on mixed targets while skipping extras in numbered volumes`() {
        val prev = listOf(
            chapter(id = 1, volume = "1", number = "1", read = true),
            chapter(id = 2, volume = "2", number = "5", read = true),
            chapter(id = 3, volume = "3", number = "11", read = true),
            chapter(id = 4, volume = "3", number = "12", read = false),
        )
        val target = listOf(
            chapter(id = 11, volume = "1"),
            chapter(id = 12, volume = "2"),
            chapter(id = 13, volume = "3", number = "11"),
            chapter(id = 14, volume = "3"),
            chapter(id = 15, volume = "3", number = "12"),
        )

        val updates = migrateChapters(prev, target).associateBy { it.id }

        updates.keys shouldContainExactlyInAnyOrder setOf(11L, 12L, 13L, 15L)
        updates[11L]?.read shouldBe true
        updates[12L]?.read shouldBe true
        updates[13L]?.read shouldBe true
        updates[15L]?.read shouldBe false
    }

    private fun chapter(
        id: Long,
        volume: String? = null,
        number: String? = null,
        read: Boolean = false,
        bookmark: Boolean = false,
        dateFetch: Instant = Instant.fromEpochMilliseconds(0),
    ) = Chapter.create().copy(
        id = id,
        volume = volume?.let(MangaOrdinal::parse),
        number = number?.let(MangaOrdinal::parse),
        read = read,
        bookmark = bookmark,
        dateFetch = dateFetch,
    )

    private companion object {
        const val CURRENT_SOURCE_ID = 10L
        const val TARGET_SOURCE_ID = 20L
    }
}
// KUN <--
