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
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.domain.source.models.RemoteMangaUpdate
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import kotlin.time.Clock
import kotlin.time.Instant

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
        fetchWindow: ClosedRange<Instant>? = null,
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
        fetchWindow: ClosedRange<Instant>? = null,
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
            val remoteManga = if (updateDetails) {
                update.manga
            } else {
                manga.toSManga().apply { memo = update.manga.memo }
            }
            awaitUpdateFromSource(manga, remoteManga, manualFetch)
            // SY -->
            val newChapters = if (source is MergedSource) {
                source.fetchChaptersAndSync(manga, downloadChapters = manualFetch)
                // KMK -->
                // KUN --> upstream 27cee4dfc3 renamed `fetchChapters` to `updateChapters`
            } else if (!updateChapters && update.chapters.isEmpty()) {
                // KUN <--
                // Chapters weren't fetched, so these are the manga's DB chapters, not the source's: none means
                // the manga hasn't fetched any yet, not that the source has none. Syncing them would only throw
                // NoChaptersException after the details above were saved.
                emptyList()
                // KMK <--
            } else {
                // SY <--
                syncChaptersWithSource.await(
                    rawSourceChapters = update.chapters,
                    manga = manga,
                    source = source,
                    manualFetch = manualFetch,
                    fetchWindow = fetchWindow,
                )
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
        } catch (e: Exception) {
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
        manualFetch: Boolean,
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

        val success = mangaRepository.updateRemote(
            MangaRemoteUpdate(
                id = localManga.id,
                title = title,
                coverLastModified = coverLastModified,
                author = remoteManga.author,
                artist = remoteManga.artist,
                description = remoteManga.description,
                genre = remoteManga.getGenres(),
                thumbnailUrl = thumbnailUrl,
                status = remoteManga.status.toLong(),
                updateStrategy = remoteManga.update_strategy,
                initialized = true,
                memo = remoteManga.memo,
            ),
        )
        if (success && title != null) {
            downloadManager.renameManga(localManga, title)
        }
        return success
    }
}
