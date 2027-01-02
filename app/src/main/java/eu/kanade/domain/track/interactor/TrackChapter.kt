package eu.kanade.domain.track.interactor

import android.content.Context
import dev.zacsweers.metro.Inject
import eu.kanade.domain.track.model.applyReadProgress
import eu.kanade.domain.track.model.hasNewChapter
import eu.kanade.domain.track.model.hasNewVolume
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.domain.track.service.DelayedTrackingUpdateWorker
import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.mdlist.MdList
import exh.md.utils.FollowStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.ReadingProgress
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.UpsertTrack
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.model.TrackDate
import kotlin.time.Clock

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
    suspend fun await(context: Context, mangaId: Long, progress: ReadingProgress, setupJobOnFailure: Boolean = true) {
        coroutineScope {
            val tracks = getTracks.await(mangaId)
            if (tracks.isEmpty()) return@coroutineScope
            // KNS --> never send an invalid chapter number to a service
            if (progress.number?.isFinite() == false || progress.volume?.isFinite() == false) return@coroutineScope
            // KNS <--

            tracks.mapNotNull { track ->
                val service = trackerManager.get(track.trackerId)
                if (
                    service == null ||
                    !service.isLoggedIn /* SY --> */ ||
                    (service is MdList && track.status == FollowStatus.UNFOLLOWED.long)/* SY <-- */
                ) {
                    return@mapNotNull null
                }

                val waitingItem = delayedTrackingStore.getItems().find { it.trackId == track.id }
                val lastReadVolume = if (service.supportsVolumes) {
                    maxOf(progress.volume ?: 0.0, waitingItem?.lastVolumeRead ?: 0.0)
                } else {
                    0.0
                }
                val lastReadChapter = maxOf(progress.number ?: 0.0, waitingItem?.lastChapterRead ?: 0.0)
                val newProgress = ReadingProgress(lastReadVolume, lastReadChapter)
                if (!newProgress.hasNewVolume(track, service) && !newProgress.hasNewChapter(track, service)) {
                    return@mapNotNull null
                }

                async {
                    // A chapter that had to wait was read earlier
                    val readDate = waitingItem
                        ?.takeIf { it.lastVolumeRead == lastReadVolume && it.lastChapterRead == lastReadChapter }
                        ?.lastReadDate
                        ?: service.toTrackDate(Clock.System.now())
                    runCatching {
                        try {
                            val refreshed = service.refresh(track.toDbTrack()).toDomainTrack(idRequired = true)!!
                            // KNS --> a tracker may know better whether this is the end of the series
                            val update = refreshed.applyReadProgress(newProgress, service)
                            // KNS <--
                            val updatedTrack = update.track
                                .withReadingDates(
                                    previous = refreshed,
                                    tracker = service,
                                    isFinishing = update.isCompleting,
                                    startDate = waitingItem?.firstReadDate ?: readDate,
                                    readDate = readDate,
                                )
                            // KNS --> the record the service returns is the one saved
                            val saved = service.update(updatedTrack.toDbTrack())
                                .toDomainTrack(idRequired = true) ?: updatedTrack
                            upsertTrack.await(saved)
                            // KNS <--
                            delayedTrackingStore.remove(track.id)
                        } catch (e: Exception) {
                            delayedTrackingStore.add(track.id, lastReadVolume, lastReadChapter, readDate)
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

    private fun Track.withReadingDates(
        previous: Track,
        tracker: Tracker,
        isFinishing: Boolean,
        startDate: TrackDate,
        readDate: TrackDate,
    ): Track {
        if (!tracker.supportsReadingDates || previous.status == tracker.getCompletionStatus()) return this

        // An entry that already has progress gets no start date, since it isn't known or was removed
        val hasProgress = previous.lastReadVolume > 0 || previous.lastReadChapter > 0
        val isStarting = !hasProgress && previous.status != tracker.getRereadingStatus()
        return copy(
            startDate = if (isStarting && this.startDate == null) startDate else this.startDate,
            // KNS --> finishing a reread keeps the date the entry was first finished
            finishDate = if (isFinishing) this.finishDate ?: readDate else this.finishDate,
            // KNS <--
        )
    }
}
