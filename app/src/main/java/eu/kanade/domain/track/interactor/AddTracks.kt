package eu.kanade.domain.track.interactor

import android.content.Context
import dev.zacsweers.metro.Inject
import eu.kanade.domain.track.model.applyReadProgress
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.toReadingProgress
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.interactor.UpsertTrack
import tachiyomi.i18n.kmk.KMR
import kotlin.time.Clock
import tachiyomi.domain.track.model.Track as DomainTrack

@Inject
class AddTracks(
    private val upsertTrack: UpsertTrack,
    private val syncChapterProgressWithTrack: SyncChapterProgressWithTrack,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val trackerManager: TrackerManager,
    private val getHistory: GetHistory,
    private val context: Context,
    // KNS -->
    private val applyPriorityTrackerMetadata: ApplyPriorityTrackerMetadata,
    // KNS <--
) {

    suspend fun bind(tracker: Tracker, item: Track, mangaId: Long) = withContext(Dispatchers.IO) {
        val allChapters = getChaptersByMangaId.await(mangaId)
        val hasReadChapters = allChapters.any { it.read }
        // KNS --> keep the record the service returned from binding
        val bound = tracker.bind(item, hasReadChapters)

        val track = bound.toDomainTrack(idRequired = false) ?: return@withContext
        // KNS <--
        upsertTrack.await(track)

        if (tracker is EnhancedTracker) {
            syncProgress(mangaId, track, tracker)
            // KNS -->
            applyPriorityTrackerMetadata(mangaId)
            // KNS <--
            return@withContext
        }

        if (hasReadChapters) addProgress(tracker, track, allChapters, mangaId)
        // KNS -->
        // Binding succeeded: the preferred tracker may now be a different one
        applyPriorityTrackerMetadata(mangaId)
        // KNS <--
    }

    private suspend fun syncProgress(mangaId: Long, track: DomainTrack, tracker: Tracker) {
        syncChapterProgressWithTrack.await(mangaId, track, tracker)
            // KMK -->
            ?.let {
                withUIContext {
                    context.toast(context.stringResource(KMR.strings.sync_progress_from_trackers_up_to_chapter, it))
                }
            }
        // KMK <--
    }

    private suspend fun addProgress(tracker: Tracker, track: DomainTrack, allChapters: List<Chapter>, mangaId: Long) {
        // KNS --> a tracker may know better whether this is the end of the series
        val update = track.applyReadProgress(allChapters.toReadingProgress(), tracker)
        // KNS <--
        val readDates = if (tracker.supportsReadingDates) {
            getHistory.await(mangaId).mapNotNull { it.readAt }
        } else {
            emptyList()
        }
        val startDate = if (tracker.supportsReadingDates) {
            track.startDate ?: readDates.minOrNull()?.let(tracker::toTrackDate)
        } else {
            track.startDate
        }
        val finishDate = if (update.isCompleting && tracker.supportsReadingDates) {
            track.finishDate
                ?: readDates.maxOrNull()?.let(tracker::toTrackDate)
                ?: tracker.toTrackDate(Clock.System.now())
        } else {
            track.finishDate
        }

        if (!update.hasNewProgress && startDate == track.startDate && finishDate == track.finishDate) return

        val updatedTrack = update.track.copy(startDate = startDate, finishDate = finishDate)
        // KNS --> save the record the service returned
        val saved = tracker.update(updatedTrack.toDbTrack()).toDomainTrack(idRequired = false) ?: updatedTrack
        upsertTrack.await(saved)
        // KNS <--
    }

    suspend fun bindEnhancedTrackers(manga: Manga, source: Source) = withContext(Dispatchers.IO) {
        trackerManager.loggedInTrackers()
            .filterIsInstance<EnhancedTracker>()
            .filter { it.accept(source) }
            .forEach { service ->
                try {
                    service.match(manga)?.let { track ->
                        track.manga_id = manga.id
                        bind(service as Tracker, track, manga.id)
                    }
                } catch (e: Exception) {
                    logcat(
                        LogPriority.WARN,
                        e,
                    ) { "Could not match manga: ${manga.title} with service $service" }
                }
            }
    }
}
