package eu.kanade.tachiyomi.data.track

import tachiyomi.domain.track.model.Track
import kotlin.time.Instant

// KNS -->
/**
 * Reading progress set in the unified tracker editor. Like the dates set while reading, its dates only fill a missing
 * one, so a reread never replaces the dates of the first reading.
 */
object ReadingDates {
    /**
     * The [track] moved to [chapter] and/or [volume], with the status and the dates that reading up to there at [now]
     * sets.
     */
    suspend fun afterReading(
        service: Tracker,
        track: Track,
        now: Instant,
        volume: Double? = null,
        chapter: Double? = null,
    ): Track {
        val moved = track.copy(
            lastReadVolume = volume ?: track.lastReadVolume,
            lastReadChapter = chapter ?: track.lastReadChapter,
        )
        if (track.status == service.getCompletionStatus()) return moved
        // Volumes only count as reading for an entry without chapter progress
        if (chapter == null && moved.lastReadChapter > 0) return moved

        val reachesTotal = (chapter != null && track.totalChapters > 0 && chapter.toLong() == track.totalChapters) ||
            (
                volume != null &&
                    moved.lastReadChapter == 0.0 &&
                    track.totalVolumes > 0 &&
                    volume.toLong() == track.totalVolumes
                )
        val end = service.checkSeriesEnd(moved, reachesTotal)
        val isRereading = track.status == service.getRereadingStatus()
        val hadProgress = track.lastReadVolume > 0 || track.lastReadChapter > 0
        val isStarting = !hadProgress && (moved.lastReadVolume > 0 || moved.lastReadChapter > 0) && !isRereading
        val date = service.toTrackDate(now).takeIf { service.supportsReadingDates }
        return moved.copy(
            totalChapters = end.totalChapters,
            lastReadVolume = if (end.isReached && service.supportsVolumes) {
                maxOf(moved.lastReadVolume, track.totalVolumes.toDouble())
            } else {
                moved.lastReadVolume
            },
            lastReadChapter = if (end.isReached) {
                maxOf(moved.lastReadChapter, end.totalChapters.toDouble())
            } else {
                moved.lastReadChapter
            },
            status = when {
                end.isReached -> service.getCompletionStatus()
                isRereading -> track.status
                else -> service.getReadingStatus()
            },
            startDate = track.startDate ?: date.takeIf { isStarting },
            finishDate = track.finishDate ?: date.takeIf { end.isReached },
        )
    }
}
// KNS <--
