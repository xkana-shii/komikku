package mihon.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.all.EHentai
import eu.kanade.tachiyomi.source.online.all.MergedSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import logcat.LogPriority
import mihon.domain.manga.model.toDomain
import mihon.domain.source.models.RemoteMangaUpdate
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import kotlin.time.Clock

@Inject
class UpdateMangaFromRemote(
    private val sourceManager: SourceManager,
    private val chapterRepository: ChapterRepository,
    private val mangaRepository: MangaRepository,
    private val syncChaptersWithSource: SyncChaptersWithSource,
    private val coverCache: CoverCache,
    private val libraryPreferences: LibraryPreferences,
    private val downloadManager: DownloadManager,
    // KNS -->
    private val applyPriorityTrackerMetadata: eu.kanade.domain.track.interactor.ApplyPriorityTrackerMetadata,
    // KNS <--
) {
    /**
     * @param manualFetch Default: `false`. If `true`, it will update cover's last modified date & fetchInterval.
     * It will also mean `downloadChapters = true` if source is [MergedSource].
     *
     * If neither [fetchDetails] nor [fetchChapters] is `true`, it will only update cover's last modified date & fetchInterval,
     * and also perform renaming downloaded folders.
     *
     * KMK -->
     * If [fetchChapters] is `false` and the manga has no chapters, chapters aren't synced: nothing is thrown, no new
     * chapters are returned, and the fetchInterval isn't updated even with [manualFetch].
     * KMK <--
     */
    suspend operator fun invoke(
        manga: Manga,
        updateDetails: Boolean = false,
        updateChapters: Boolean = false,
        manualFetch: Boolean = false,
        fetchWindow: ClosedRange<LocalDate>? = null,
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ): Result<RemoteMangaUpdate> {
        val source = sourceManager.getOrStub(manga.source)
        return invoke(
            source = source,
            manga = manga,
            updateDetails = updateDetails,
            updateChapters = updateChapters,
            manualFetch = manualFetch,
            // KMK -->
            fetchWindow = fetchWindow,
            // KMK <--
            // SY -->
            throttleFunc = throttleFunc,
            // SY <--
        )
    }

    /**
     * @param source Manually specify a source instead of getting it from `manga.source`.
     *
     * @param manualFetch Default: `false`. If `true`, it will update cover's last modified date & fetchInterval.
     * It will also mean `downloadChapters = true` if source is [MergedSource].
     *
     * If neither [fetchDetails] nor [fetchChapters] is `true`, it will only update cover's last modified date & fetchInterval,
     * and also perform renaming downloaded folders.
     *
     * KMK -->
     * If [fetchChapters] is `false` and the manga has no chapters, chapters aren't synced: nothing is thrown, no new
     * chapters are returned, and the fetchInterval isn't updated even with [manualFetch].
     * KMK <--
     */
    suspend operator fun invoke(
        source: Source,
        manga: Manga,
        updateDetails: Boolean = false,
        updateChapters: Boolean = false,
        manualFetch: Boolean = false,
        fetchWindow: ClosedRange<LocalDate>? = null,
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ): Result<RemoteMangaUpdate> = withContext(Dispatchers.IO) {
        try {
            val chapters = chapterRepository.getChapterByMangaId(manga.id)
                .sortedBy { it.sourceOrder }
            // SY -->
            val update = if (source is EHentai) {
                // KUN --> upstream 27cee4dfc3 renamed the flags and always fetches details
                source.getMangaUpdate(
                    manga = manga.toSManga(),
                    chapters = chapters.map(Chapter::toSChapter),
                    fetchDetails = true,
                    fetchChapters = updateChapters,
                    throttleFunc = throttleFunc,
                )
                // KUN <--
            } else {
                // SY <--
                source.getMangaUpdate(
                    manga = manga.toSManga(),
                    chapters = chapters.map(Chapter::toSChapter),
                    fetchDetails = true,
                    fetchChapters = updateChapters,
                )
            }
            val newChapters = coroutineScope {
                val sourceChapters = async { update.chapters() }
                val fetchedManga = update.manga()
                val remoteManga = if (updateDetails) {
                    fetchedManga
                } else {
                    manga.toSManga().apply { memo = fetchedManga.memo }
                }
                val language = (remoteManga.language?.takeIf { it.isNotEmpty() } ?: source.language).lowercase()
                awaitUpdateFromSource(
                    localManga = manga,
                    remoteManga = remoteManga,
                    language = language,
                    manualFetch = manualFetch,
                    initialized = updateDetails || manga.initialized,
                )
                val fetchedChapters = sourceChapters.await()
                // SY -->
                if (source is MergedSource) {
                    source.fetchChaptersAndSync(manga.copy(language = language), downloadChapters = manualFetch)
                    // KMK -->
                    // KUN --> upstream 27cee4dfc3 renamed `fetchChapters` to `updateChapters`
                } else if (!updateChapters && fetchedChapters.isEmpty()) {
                    // KUN <--
                    // Chapters weren't fetched, so these are the manga's DB chapters, not the source's: none means
                    // the manga hasn't fetched any yet, not that the source has none. Syncing them would only throw
                    // NoChaptersException after the details above were saved.
                    emptyList()
                    // KMK <--
                } else {
                    // SY <--
                    syncChaptersWithSource.await(
                        rawSourceChapters = fetchedChapters,
                        manga = manga.copy(language = language),
                        source = source,
                        manualFetch = manualFetch,
                        fetchWindow = fetchWindow,
                    )
                }
            }
            // KNS -->
            // After the source update, so the tracker metadata is what the entry ends up with. Best effort and
            // bounded: a slow tracker never delays or fails the update.
            if (manga.favorite) {
                kotlinx.coroutines.withTimeoutOrNull(TRACKER_METADATA_TIMEOUT_MS) {
                    applyPriorityTrackerMetadata(manga.id)
                }
            }
            // KNS <--
            val updatedManga = mangaRepository.getMangaById(manga.id)
            Result.success(RemoteMangaUpdate(manga = updatedManga, newChapters = newChapters))
            // KMK -->
            // Throwable, not Exception: an Error from the extension (TODO(), a class missing from the app) would escape
            // the Result and crash the callers that only read it, such as adding a title to the library from browse
        } catch (e: Throwable) {
            // KMK <--
            // KUN -->
            // A real cancellation of the calling coroutine propagates instead of being returned as a
            // failed result; an extension's CancellationException while the coroutine is still active
            // stays a failure like any other extension error.
            currentCoroutineContext().ensureActive()
            // KUN <--
            logcat(LogPriority.ERROR, e)
            Result.failure(e)
        }
    }

    // KNS -->
    private companion object {
        const val TRACKER_METADATA_TIMEOUT_MS = 10_000L
    }
    // KNS <--

    private suspend fun awaitUpdateFromSource(
        localManga: Manga,
        remoteManga: SManga,
        language: String,
        manualFetch: Boolean,
        initialized: Boolean,
    ): Boolean {
        val remoteTitle = try {
            remoteManga.title
        } catch (_: UninitializedPropertyAccessException) {
            ""
        }

        // if the manga isn't a favorite (or 'update titles' preference is enabled), set its title from source and update in db
        val title =
            if (remoteTitle.isNotEmpty() && (!localManga.favorite || libraryPreferences.updateMangaTitles.get())) {
                remoteTitle
            } else {
                null
            }

        val coverLastModified = when {
            // Never refresh covers if the url is empty to avoid "losing" existing covers
            remoteManga.thumbnail_url.isNullOrEmpty() -> null
            // KMK -->
            // Compare source URL with source URL: `thumbnailUrl` would be the user's custom cover URL
            // when one is set, so the cover cache would be wiped on every update.
            !manualFetch && localManga.ogThumbnailUrl == remoteManga.thumbnail_url -> null
            // KMK <--
            localManga.isLocal() -> Clock.System.now()
            localManga.hasCustomCover(coverCache) -> {
                coverCache.deleteFromCache(localManga, false)
                null
            }
            else -> {
                coverCache.deleteFromCache(localManga, false)
                Clock.System.now()
            }
        }

        val thumbnailUrl = remoteManga.thumbnail_url?.takeIf { it.isNotEmpty() }

        val altTitles = remoteManga.altTitles
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != (title ?: localManga.title) }
            .distinct()

        val success = mangaRepository.updateRemote(
            MangaRemoteUpdate(
                id = localManga.id,
                title = title,
                coverLastModified = coverLastModified,
                author = remoteManga.author,
                artist = remoteManga.artist,
                description = remoteManga.description,
                genre = remoteManga.genres.ifEmpty { null },
                thumbnailUrl = thumbnailUrl,
                altTitles = altTitles,
                banner = remoteManga.banner?.takeIf { it.isNotEmpty() },
                language = language,
                contentRating = remoteManga.contentRating?.toDomain(),
                rating = remoteManga.rating?.toDomain(),
                preferredReadingMode = remoteManga.readingMode?.toDomain(),
                originalLanguage = remoteManga.originalLanguage?.ifEmpty { null }?.lowercase(),
                externalLinks = remoteManga.externalLinks.toDomain(),
                extraInfo = remoteManga.extraInfo.toDomain(),
                trackers = remoteManga.trackers.toDomain(),
                stats = remoteManga.stats.toDomain(),
                status = MangaStatus.fromCode(remoteManga.status),
                updateStrategy = remoteManga.update_strategy,
                initialized = initialized,
                memo = remoteManga.memo,
            ),
        )
        if (success && title != null) {
            downloadManager.renameManga(localManga, title)
        }
        return success
    }
}
