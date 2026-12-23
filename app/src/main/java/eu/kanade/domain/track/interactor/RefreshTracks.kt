package eu.kanade.domain.track.interactor

import android.content.Context
import dev.zacsweers.metro.Inject
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.UpsertTrack
import tachiyomi.i18n.kmk.KMR

@Inject
class RefreshTracks(
    private val getTracks: GetTracks,
    private val trackerManager: TrackerManager,
    private val upsertTrack: UpsertTrack,
    private val syncChapterProgressWithTrack: SyncChapterProgressWithTrack,
    private val context: Context,
    // KNS -->
    private val unifiedTrackerEdits: UnifiedTrackerEdits,
    private val applyPriorityTrackerMetadata: ApplyPriorityTrackerMetadata,
    // KNS <--
) {

    /**
     * Fetches updated tracking data from all logged in trackers.
     * Also sync chapter progress with the [EnhancedTracker] or all trackers based on [enhancedTrackersOnly].
     *
     * @return Failed updates.
     */
    suspend fun await(
        mangaId: Long,
        // KMK -->
        enhancedTrackersOnly: Boolean = true,
        // KMK <--
    ): List<Pair<Tracker?, Throwable>> {
        // KNS -->
        val failures = supervisorScope {
            getTracks.await(mangaId)
                .map { it to trackerManager.get(it.trackerId) }
                .filter { (_, service) -> service?.isLoggedIn == true }
                .map { (track, service) ->
                    async(Dispatchers.IO) {
                        return@async try {
                            val updatedTrack = service!!.refresh(track.toDbTrack()).toDomainTrack()!!
                            // KUN -->
                            // A refresh that changed nothing needs no write: the manga_track
                            // update trigger would bump the manga version and invalidate the
                            // library views for the same row.
                            if (updatedTrack != track) {
                                upsertTrack.await(updatedTrack)
                            }
                            // KUN <--
                            // KMK -->
                            if (!enhancedTrackersOnly) {
                                syncChapterProgressWithTrack.sync(mangaId, updatedTrack, service)
                            } else {
                                // KMK <--
                                syncChapterProgressWithTrack.await(mangaId, updatedTrack, service)
                            }
                                // KMK -->
                                ?.let {
                                    withUIContext {
                                        context.toast(context.stringResource(KMR.strings.sync_progress_from_trackers_up_to_chapter, it))
                                    }
                                }
                            // KMK <--
                            null
                        } catch (e: Throwable) {
                            service to e
                        }
                    }
                }
                .awaitAll()
                .filterNotNull()
        }
        // The refreshed records are now the current state of the services: bring the others in step with the
        // preferred tracker. A tracker that failed to refresh is not trusted (the preferred one pauses the sync).
        unifiedTrackerEdits.sync(mangaId, unreliableTrackerIds = failures.mapNotNullTo(mutableSetOf()) { it.first?.id })
        // Reuses the metadata fetched earlier; only changed details are written
        applyPriorityTrackerMetadata(mangaId)
        return failures
        // KNS <--
    }
}
