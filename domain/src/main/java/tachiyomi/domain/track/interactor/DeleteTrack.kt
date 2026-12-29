package tachiyomi.domain.track.interactor

import dev.zacsweers.metro.Inject
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.sync.TrackerUnlinkRecorder
import tachiyomi.domain.track.repository.TrackRepository

@Inject
class DeleteTrack(
    private val trackRepository: TrackRepository,
    // KNS -->
    private val unlinkRecorder: TrackerUnlinkRecorder,
    // KNS <--
) {

    suspend fun await(mangaId: Long, trackerId: Long) {
        try {
            trackRepository.delete(mangaId, trackerId)
            // KNS -->
            unlinkRecorder.rememberUnlinked(mangaId, trackerId)
            // KNS <--
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }
}
