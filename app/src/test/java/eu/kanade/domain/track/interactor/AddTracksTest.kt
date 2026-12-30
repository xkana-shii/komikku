package eu.kanade.domain.track.interactor

import android.content.Context
import eu.kanade.tachiyomi.KIRITIMATI
import eu.kanade.tachiyomi.data.track.TestTracker
import eu.kanade.tachiyomi.data.track.TestTracker.Companion.COMPLETED
import eu.kanade.tachiyomi.data.track.TestTracker.Companion.PLAN_TO_READ
import eu.kanade.tachiyomi.data.track.TestTracker.Companion.READING
import eu.kanade.tachiyomi.data.track.trackedEntry
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import mihon.app.di.AppGraph
import mihon.core.metro.GraphProvider
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.model.History
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.model.TrackDate
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.util.TimeZone
import kotlin.time.Clock
import kotlin.time.Instant

class AddTracksTest {

    private val firstRead = Instant.parse("2026-11-20T20:43:07Z")
    private val lastRead = Instant.parse("2026-12-20T20:43:07Z")
    private val firstDay = TrackDate.Day(LocalDate(2026, 11, 21))
    private val lastDay = TrackDate.Day(LocalDate(2026, 12, 21))
    private lateinit var previousTimeZone: TimeZone
    private lateinit var previousInjekt: InjektScope

    @BeforeEach
    fun setUp() {
        previousTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(KIRITIMATI))
        val appGraph = mockk<AppGraph> {
            every { upsertTrack } returns mockk(relaxed = true)
            every { context } returns mockk(relaxed = true)
        }
        val appContext = mockk<Context>(moreInterfaces = arrayOf(GraphProvider::class)) {
            every { applicationContext } returns this
            @Suppress("UNCHECKED_CAST")
            every { (this@mockk as GraphProvider<AppGraph>).graph } returns appGraph
        }
        previousInjekt = Injekt
        Injekt = InjektScope(DefaultRegistrar()).apply { addSingleton<Context>(appContext) }
        mockkObject(Clock.System)
        every { Clock.System.now() } returns Instant.parse("2026-12-26T12:00:00Z")
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(Clock.System)
        Injekt = previousInjekt
        TimeZone.setDefault(previousTimeZone)
    }

    @Test
    fun `an entry read to the end is completed on the day it was finished`() = runTest {
        val track = addTracker(readChapters = 9)

        track.status shouldBe COMPLETED
        track.lastChapterRead shouldBe 9.0
        track.startDate shouldBe firstDay
        track.finishDate shouldBe lastDay
    }

    @Test
    fun `an entry read to the end keeps the dates of the tracker`() = runTest {
        val startDate = TrackDate.Day(LocalDate(2026, 1, 1))
        val finishDate = TrackDate.Day(LocalDate(2026, 1, 2))

        val track = addTracker(readChapters = 9, startDate = startDate, finishDate = finishDate)

        track.status shouldBe COMPLETED
        track.startDate shouldBe startDate
        track.finishDate shouldBe finishDate
    }

    @Test
    fun `an entry read to the end without a history is completed today`() = runTest {
        val track = addTracker(readChapters = 9, readDates = emptyList())

        track.status shouldBe COMPLETED
        track.startDate shouldBe null
        track.finishDate shouldBe TrackDate.Day(LocalDate(2026, 12, 27))
    }

    @Test
    fun `an entry that is still being read only gets a start date`() = runTest {
        val track = addTracker(readChapters = 5)

        track.status shouldBe READING
        track.lastChapterRead shouldBe 5.0
        track.startDate shouldBe firstDay
        track.finishDate shouldBe null
    }

    @Test
    fun `the decimals of the last read chapter are kept`() = runTest {
        val track = addTracker(readChapters = 5, extraChapter = "5.5")

        track.lastChapterRead shouldBe 5.5
    }

    /** Returns the track as the tracker has it in the end. */
    private suspend fun addTracker(
        readChapters: Int,
        extraChapter: String? = null,
        readDates: List<Instant> = listOf(lastRead, firstRead),
        startDate: TrackDate? = null,
        finishDate: TrackDate? = null,
    ): Track {
        val tracker = TestTracker()
        val item = trackedEntry(PLAN_TO_READ, startDate, finishDate).apply { total_chapters = 9 }
        val chapters = (1..9).map {
            Chapter.create().copy(number = "$it", read = it <= readChapters)
        }
        val extraChapters = listOfNotNull(extraChapter).map {
            Chapter.create().copy(number = it, read = true)
        }
        val history = readDates.map { History.create().copy(readAt = it) }

        AddTracks(
            upsertTrack = mockk(relaxed = true),
            syncChapterProgressWithTrack = mockk { coEvery { await(any(), any(), any()) } returns null },
            getChaptersByMangaId = mockk { coEvery { await(any()) } returns chapters + extraChapters },
            trackerManager = mockk(),
            getHistory = mockk { coEvery { await(any()) } returns history },
            context = mockk(relaxed = true),
            applyPriorityTrackerMetadata = mockk(relaxed = true),
        ).bind(tracker, item, mangaId = 1)

        return tracker.sentTracks.last()
    }
}
