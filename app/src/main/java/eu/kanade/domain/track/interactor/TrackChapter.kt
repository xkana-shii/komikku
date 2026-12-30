package eu.kanade.domain.track.interactor

import android.content.Context
import dev.zacsweers.metro.Inject
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.domain.track.service.DelayedTrackingUpdateWorker
import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.data.track.ReadingDates
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.mdlist.MdList
import exh.md.utils.FollowStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.UpsertTrack
import tachiyomi.domain.track.model.TrackDate
import kotlin.time.Clock
import eu.kanade.tachiyomi.data.database.models.Track as DbTrack

@Inject
class TrackChapter(
    private val getTracks: GetTracks,
    private val trackerManager: TrackerManager,
    private val upsertTrack: UpsertTrack,
    private val delayedTrackingStore: DelayedTrackingStore,
    // KNS -->
    private val unifiedTrackerEdits: UnifiedTrackerEdits,
    // KNS <--
) {

    /**
     * Fetches updated tracking data from all logged in trackers.
     * Then update chapter progress to all trackers.
     * This does not update local chapters' read status.
     */
    suspend fun await(context: Context, mangaId: Long, chapterNumber: Double, setupJobOnFailure: Boolean = true) {
        coroutineScope {
            val tracks = getTracks.await(mangaId)
            if (tracks.isEmpty()) return@coroutineScope
            // KNS --> never send an invalid chapter number to a service
            if (!chapterNumber.isFinite() || chapterNumber < 0) return@coroutineScope
            // KNS <--

            tracks.mapNotNull { track ->
                val service = trackerManager.get(track.trackerId)
                if (
                    service == null ||
                    !service.isLoggedIn ||
                    chapterNumber <= track.lastChapterRead /* SY --> */ ||
                    (service is MdList && track.status == FollowStatus.UNFOLLOWED.long)/* SY <-- */
                ) {
                    return@mapNotNull null
                }

                async {
                    val waitingItem = delayedTrackingStore
                        .getItems()
                        .find { it.trackId == track.id }
                    // A chapter that had to wait was read earlier
                    val readDate = waitingItem
                        ?.takeIf { it.lastChapterRead == chapterNumber.toFloat() }
                        ?.lastReadDate
                        ?: service.toTrackDate(Clock.System.now())
                    runCatching {
                        try {
                            val refreshedTrack = service.refresh(track.toDbTrack())
                            setReadingDates(
                                track = refreshedTrack,
                                tracker = service,
                                chapterNumber = chapterNumber,
                                startDate = waitingItem?.firstReadDate ?: readDate,
                                readDate = readDate,
                            )
                            // KNS --> a service that is already further ahead (read elsewhere) is not
                            // moved back, and the record the service returns is the one saved
                            val refreshed = refreshedTrack.toDomainTrack(idRequired = true)!!
                            val updatedTrack = refreshed
                                .copy(lastChapterRead = maxOf(refreshed.lastChapterRead, chapterNumber))
                            val saved = service.update(updatedTrack.toDbTrack(), true)
                                .toDomainTrack(idRequired = true) ?: updatedTrack
                            upsertTrack.await(saved)
                            // KNS <--
                            delayedTrackingStore.remove(track.id)
                        } catch (e: Exception) {
                            delayedTrackingStore.add(track.id, chapterNumber, readDate)
                            if (setupJobOnFailure) {
                                DelayedTrackingUpdateWorker.setupTask(context)
                            }
                            throw e
                        }
                    }
                }
            }
                .awaitAll()
                .mapNotNull { it.exceptionOrNull() }
                .forEach { logcat(LogPriority.WARN, it) }
            // KNS --> the other fields of the preferred tracker (a status it set itself, say) follow the reading
            unifiedTrackerEdits.sync(mangaId)
            // KNS <--
        }
    }

    private fun setReadingDates(
        track: DbTrack,
        tracker: Tracker,
        chapterNumber: Double,
        startDate: TrackDate,
        readDate: TrackDate,
    ) {
        if (!tracker.supportsReadingDates || track.status == tracker.getCompletionStatus()) return

        // KNS --> only a series MangaBaka lists as completed is finished by its last chapter
        val isFinishing = ReadingDates.finishes(tracker, track.total_chapters, chapterNumber)
        // KNS <--
        // An entry that already has progress gets no start date, since it isn't known or was removed
        val isStarting = track.last_chapter_read == 0.0 && track.status != tracker.getRereadingStatus()
        if (isStarting && track.started_reading_date == null) {
            track.started_reading_date = startDate
        }
        // KNS --> finishing a reread keeps the date the entry was first finished
        if (isFinishing && track.finished_reading_date == null) {
            // KNS <--
            track.finished_reading_date = readDate
        }
    }
}
