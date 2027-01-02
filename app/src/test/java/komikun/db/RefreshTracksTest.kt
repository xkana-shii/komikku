package komikun.db

import android.content.Context
import eu.kanade.domain.track.interactor.RefreshTracks
import eu.kanade.domain.track.interactor.SyncChapterProgressWithTrack
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.UpsertTrack
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.model.TrackDate
import kotlin.time.Instant

class RefreshTracksTest {

    @Test
    fun `an unchanged refreshed track skips the upsert but still syncs chapters`(): Unit = runBlocking {
        val track = track()
        val tracker = loggedInTracker()
        val getTracks = mockk<GetTracks> {
            coEvery { await(MANGA_ID) } returns listOf(track)
        }
        val trackerManager = mockk<TrackerManager> {
            every { get(TRACKER_ID) } returns tracker
        }
        val upsertTrack = mockk<UpsertTrack>(relaxed = true)
        val sync = mockk<SyncChapterProgressWithTrack>(relaxed = true)
        coEvery { tracker.refresh(any()) } returns track.toDbTrack()
        coEvery { sync.await(MANGA_ID, any(), tracker) } returns null
        val refreshTracks = RefreshTracks(
            getTracks = getTracks,
            trackerManager = trackerManager,
            upsertTrack = upsertTrack,
            syncChapterProgressWithTrack = sync,
            context = mockk<Context>(relaxed = true),
            // KNS -->
            unifiedTrackerEdits = mockk(relaxed = true),
            applyPriorityTrackerMetadata = mockk(relaxed = true),
            // KNS <--
        )

        refreshTracks.await(MANGA_ID) shouldBe emptyList()

        coVerify(exactly = 0) { upsertTrack.await(any()) }
        coVerify(exactly = 1) { sync.await(MANGA_ID, track, tracker) }
    }

    @Test
    fun `a refreshed track that changed any field is upserted and synced`(): Unit = runBlocking {
        val changes: List<Pair<String, (Track) -> Track>> = listOf(
            "lastReadChapter" to { it.copy(lastReadChapter = 15.0) },
            "score" to { it.copy(score = 8.0) },
            "status" to { it.copy(status = 2L) },
            "title" to { it.copy(title = "Other Title") },
            "totalChapters" to { it.copy(totalChapters = 25L) },
            "startDate" to { it.copy(startDate = TrackDate.Moment(Instant.fromEpochMilliseconds(3_000L))) },
            "finishDate" to { it.copy(finishDate = TrackDate.Moment(Instant.fromEpochMilliseconds(4_000L))) },
            "private" to { it.copy(private = true) },
            "remoteUrl" to { it.copy(remoteUrl = "https://example.test/track/21") },
            "libraryId" to { it.copy(libraryId = 31L) },
        )

        changes.forEach { (_, change) ->
            val track = track()
            val expected = change(track)
            (expected != track) shouldBe true
            val tracker = loggedInTracker()
            val getTracks = mockk<GetTracks> {
                coEvery { await(MANGA_ID) } returns listOf(track)
            }
            val trackerManager = mockk<TrackerManager> {
                every { get(TRACKER_ID) } returns tracker
            }
            val upsertTrack = mockk<UpsertTrack>(relaxed = true)
            val sync = mockk<SyncChapterProgressWithTrack>(relaxed = true)
            coEvery { tracker.refresh(any()) } returns expected.toDbTrack()
            coEvery { sync.await(MANGA_ID, any(), tracker) } returns null
            val refreshTracks = RefreshTracks(
                getTracks = getTracks,
                trackerManager = trackerManager,
                upsertTrack = upsertTrack,
                syncChapterProgressWithTrack = sync,
                context = mockk<Context>(relaxed = true),
                // KNS -->
                unifiedTrackerEdits = mockk(relaxed = true),
                applyPriorityTrackerMetadata = mockk(relaxed = true),
                // KNS <--
            )

            refreshTracks.await(MANGA_ID) shouldBe emptyList()

            coVerify(exactly = 1) { upsertTrack.await(expected) }
            coVerify(exactly = 1) { sync.await(MANGA_ID, expected, tracker) }
        }
    }

    @Test
    fun `a tracker refresh failure is returned and writes nothing`(): Unit = runBlocking {
        val track = track()
        val tracker = loggedInTracker()
        val error = IllegalStateException("refresh failed")
        val getTracks = mockk<GetTracks> {
            coEvery { await(MANGA_ID) } returns listOf(track)
        }
        val trackerManager = mockk<TrackerManager> {
            every { get(TRACKER_ID) } returns tracker
        }
        val upsertTrack = mockk<UpsertTrack>(relaxed = true)
        val sync = mockk<SyncChapterProgressWithTrack>(relaxed = true)
        coEvery { tracker.refresh(any()) } throws error
        val refreshTracks = RefreshTracks(
            getTracks = getTracks,
            trackerManager = trackerManager,
            upsertTrack = upsertTrack,
            syncChapterProgressWithTrack = sync,
            context = mockk<Context>(relaxed = true),
            // KNS -->
            unifiedTrackerEdits = mockk(relaxed = true),
            applyPriorityTrackerMetadata = mockk(relaxed = true),
            // KNS <--
        )

        refreshTracks.await(MANGA_ID) shouldBe listOf(tracker to error)

        coVerify(exactly = 0) { upsertTrack.await(any()) }
        coVerify(exactly = 0) { sync.await(MANGA_ID, any(), any()) }
    }

    private fun loggedInTracker(): BaseTracker = mockk<BaseTracker>(relaxed = true) {
        every { isLoggedIn } returns true
    }

    private fun track(): Track = Track(
        id = 10L,
        mangaId = MANGA_ID,
        trackerId = TRACKER_ID,
        remoteId = 20L,
        libraryId = 30L,
        title = "Title",
        lastReadVolume = 0.0,
        lastReadChapter = 10.0,
        totalVolumes = 0,
        totalChapters = 20L,
        status = 1L,
        score = 5.0,
        remoteUrl = "https://example.test/track/20",
        startDate = TrackDate.Moment(Instant.fromEpochMilliseconds(1_000L)),
        finishDate = TrackDate.Moment(Instant.fromEpochMilliseconds(2_000L)),
        private = false,
    )

    private companion object {
        const val MANGA_ID = 5L
        const val TRACKER_ID = 1L
    }
}
