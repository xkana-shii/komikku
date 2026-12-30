package eu.kanade.tachiyomi.data.track

import eu.kanade.tachiyomi.data.track.mangabaka.MangaBaka
import tachiyomi.domain.track.model.Track
import kotlin.time.Instant

// KNS -->
/**
 * Reading dates of the unified tracker editor. Like the ones set while reading, they only fill a missing date, so a
 * reread never replaces the dates of the first reading.
 */
object ReadingDates {
    /** The [track], not yet moved to [chapter], with the dates that reading up to it at [now] sets. */
    fun afterReading(service: Tracker, track: Track, chapter: Double, now: Instant): Track {
        if (!service.supportsReadingDates || track.status == service.getCompletionStatus()) return track
        val isStarting = track.lastChapterRead == 0.0 && chapter > 0 && track.status != service.getRereadingStatus()
        return track.copy(
            startDate = track.startDate ?: service.toTrackDate(now).takeIf { isStarting },
            finishDate = track.finishDate
                ?: service.toTrackDate(now).takeIf { finishes(service, track.totalChapters, chapter) },
        )
    }

    /**
     * Whether reading [chapter] finishes an entry of [totalChapters]. MangaBaka's count is only the chapters so far, so
     * it sets the finish date itself once it knows that the series ended.
     */
    fun finishes(service: Tracker, totalChapters: Long, chapter: Double): Boolean =
        service !is MangaBaka && totalChapters > 0 && totalChapters == chapter.toLong()
}
// KNS <--
