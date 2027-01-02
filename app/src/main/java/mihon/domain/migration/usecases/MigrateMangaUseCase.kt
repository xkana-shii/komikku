package mihon.domain.migration.usecases

import dev.zacsweers.metro.Inject
import eu.kanade.domain.manga.interactor.GetIncludedLanguages
import eu.kanade.domain.manga.interactor.SetIncludedLanguages
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.manga.model.hasCustomInfo
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import mihon.core.metro.AppCoroutineScope
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.BookmarkColor
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.interactor.SetMangaUserInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.UpsertTrack
import kotlin.time.Clock

@Inject
class MigrateMangaUseCase(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val sourcePreferences: SourcePreferences,
    private val trackerManager: TrackerManager,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val updateManga: UpdateManga,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val updateChapter: UpdateChapter,
    private val getCategories: GetCategories,
    private val setMangaCategories: SetMangaCategories,
    private val getTracks: GetTracks,
    private val upsertTrack: UpsertTrack,
    private val coverCache: CoverCache,
    // SY -->
    private val setMangaUserInfo: SetMangaUserInfo,
    // SY <--
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    // KMK -->
    private val getHistory: GetHistory,
    private val upsertHistory: UpsertHistory,
    // KMK <--
    private val getIncludedLanguages: GetIncludedLanguages,
    private val setIncludedLanguages: SetIncludedLanguages,
) {
    private val enhancedServices by lazy { trackerManager.trackers.filterIsInstance<EnhancedTracker>() }

    suspend operator fun invoke(
        current: Manga,
        target: Manga,
        replace: Boolean,
        // KMK -->
        presetFlags: Set<MigrationFlag>? = null,
        // KMK <--
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ) {
        val targetSource = sourceManager.get(target.source) ?: return
        val currentSource = sourceManager.get(current.source)
        val flags = /* KMK --> */ presetFlags ?: /* KMK <-- */ sourcePreferences.migrationFlags.get()

        try {
            updateMangaFromRemote(
                manga = target,
                updateChapters = true,
                // SY -->
                throttleFunc = throttleFunc,
                // SY <--
            ).getOrThrow()

            // Update chapters read, bookmark and dateFetch
            if (MigrationFlag.CHAPTER in flags) {
                val prevMangaChapters = getChaptersByMangaId.await(current.id)
                val mangaChapters = getChaptersByMangaId.await(target.id)
                val chapterUpdates = migrateChapters(prevMangaChapters, mangaChapters)

                // SY -->
                val prevHistoryList = getHistory.await(current.id)
                    // SY <--
                    // KMK -->
                    .associateBy { it.chapterId }
                // KMK <--
                // SY -->
                val historyUpdates = mangaChapters.mapNotNull { mangaChapter ->
                    val prevHistory = findPreviousChapter(prevMangaChapters, mangaChapter)
                        ?.let { prevHistoryList[it.id] }
                    HistoryUpdate(
                        mangaChapter.id,
                        prevHistory?.readAt ?: return@mapNotNull null,
                        prevHistory.readDuration,
                    )
                }
                // SY <--
                updateChapter.awaitAll(chapterUpdates)
                // SY -->
                upsertHistory.awaitAll(historyUpdates)
                // SY <--
            }

            // Update categories
            if (MigrationFlag.CATEGORY in flags) {
                val categoryIds = getCategories.await(current.id).map { it.id }
                setMangaCategories.await(target.id, categoryIds)
            }

            // Update track
            // SY -->
            if (MigrationFlag.TRACK in flags) {
                // SY <--
                getTracks.await(current.id).mapNotNull { track ->
                    val updatedTrack = track.copy(mangaId = target.id)

                    val service = enhancedServices
                        .firstOrNull { it.isTrackFrom(updatedTrack, current, currentSource) }

                    if (service != null) {
                        service.migrateTrack(updatedTrack, target, targetSource)
                    } else {
                        updatedTrack
                    }
                }
                    .takeIf { it.isNotEmpty() }
                    ?.let { upsertTrack.awaitAll(it) }
            }

            // Delete downloaded
            if (MigrationFlag.REMOVE_DOWNLOAD in flags && currentSource != null) {
                // Not awaited, so a slow storage delete doesn't hold up the migration
                scope.launch { downloadManager.deleteManga(current, currentSource) }
            }

            // SY -->
            // Update custom cover and custom manga info (recheck if they exist)
            if (MigrationFlag.CUSTOM_MANGA_INFO in flags) {
                if (current.hasCustomCover(coverCache)) {
                    coverCache.getCustomCoverFile(current.id).inputStream().use {
                        coverCache.setCustomCoverToCache(target, it)
                    }
                }
                if (current.hasCustomInfo()) {
                    setMangaUserInfo.set(
                        mangaId = target.id,
                        title = current.userTitle,
                        author = current.userAuthor,
                        artist = current.userArtist,
                        thumbnailUrl = current.userThumbnailUrl,
                        description = current.userDescription,
                        genre = current.userGenre,
                        status = current.userStatus,
                        // KNS -->
                        altTitles = current.userAltTitles,
                        score = current.userScore,
                        // KNS <--
                    )
                }
            }
            // SY <--

            val currentMangaUpdate = MangaUpdate(current.id) {
                favorite = false
                dateAdded = null
            }
                .takeIf { replace }
            val targetMangaUpdate = MangaUpdate(target.id) {
                favorite = true
                chapterFlags = current.chapterFlags
                    // KMK -->
                    .takeIf { MigrationFlag.EXTRA in flags }
                // KMK <--
                viewerFlags = current.viewerFlags
                    // KMK -->
                    .takeIf { MigrationFlag.EXTRA in flags }
                // KMK <--
                dateAdded = if (replace) current.dateAdded else Clock.System.now()
                if (MigrationFlag.NOTES in flags) notes = current.notes
            }

            updateManga.awaitAll(listOfNotNull(currentMangaUpdate, targetMangaUpdate))

            val includedLanguages = getIncludedLanguages.await(current.id)
            if (includedLanguages.isNotEmpty()) {
                val targetLanguages = getChaptersByMangaId.await(target.id)
                    .mapNotNullTo(mutableSetOf()) { it.language }
                val matchingLanguages = includedLanguages.intersect(targetLanguages)
                if (matchingLanguages.isNotEmpty()) {
                    setIncludedLanguages.await(target.id, matchingLanguages)
                }
            }
        } catch (e: Throwable) {
            // KUN -->
            // Only the caller's own cancellation propagates; a CancellationException an extension throws
            // while this coroutine is still active is swallowed like any other failure here.
            currentCoroutineContext().ensureActive()
            // KUN <--
        }
    }
}

internal fun migrateChapters(
    prevChapters: List<Chapter>,
    targetChapters: List<Chapter>,
): List<ChapterUpdate> {
    val readChapters = prevChapters.filter { it.read }
    val maxVolumeRead = readChapters
        .mapNotNull { it.volume }
        .maxOrNull()
    val maxChapterRead = readChapters
        .mapNotNull { it.number }
        .maxOrNull()
    val numberedVolumes = targetChapters
        .filter { it.number != null }
        .mapNotNullTo(mutableSetOf()) { it.volume }

    return targetChapters.mapNotNull { targetChapter ->
        val volume = targetChapter.volume
        val number = targetChapter.number
        if (number == null && (volume == null || volume in numberedVolumes)) return@mapNotNull null

        val prevChapter = findPreviousChapter(prevChapters, targetChapter)

        val isRead = when {
            number != null && maxChapterRead != null -> number <= maxChapterRead
            volume != null && maxVolumeRead != null -> {
                volume < maxVolumeRead ||
                    (volume == maxVolumeRead && prevChapters.none { it.volume == volume && !it.read })
            }
            else -> false
        }

        if (prevChapter == null && !isRead) return@mapNotNull null

        ChapterUpdate(targetChapter.id) {
            if (prevChapter != null) {
                // SY -->
                // If chapters match then mark new manga's chapters read/unread as old one
                read = prevChapter.read
                // SY <--
                dateFetch = prevChapter.dateFetch
                bookmark = prevChapter.bookmark
                // KNS -->
                // The color belongs to the bookmark: it moves with it, and an unbookmarked chapter
                // resets a color the destination chapter may have had
                bookmarkColor = if (prevChapter.bookmark) prevChapter.bookmarkColor else BookmarkColor.DEFAULT_ID
                // KNS <--
                lastPageRead = prevChapter.lastPageRead
            } else {
                // Chapters that only the new entry has are read up to the latest read one
                read = true
            }
        }
    }
}

// KNS -->
/** The chapter of the migrated entry that [chapter] stands for, if any. */
private fun findPreviousChapter(prevChapters: List<Chapter>, chapter: Chapter): Chapter? = when {
    chapter.number != null -> prevChapters.find { it.isDuplicateOf(chapter) }
    chapter.volume != null -> prevChapters.find { it.number == null && it.volume == chapter.volume }
    else -> null
}
// KNS <--
