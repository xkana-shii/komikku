package eu.kanade.domain.manga.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.model.PagePreview
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.cache.PagePreviewCache
import eu.kanade.tachiyomi.source.PagePreviewPage
import eu.kanade.tachiyomi.source.PagePreviewSource
import eu.kanade.tachiyomi.source.Source
import exh.log.xLogE
import exh.source.MERGED_SOURCE_ID
import exh.source.getMainSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

@Inject
class GetPagePreviews(
    private val pagePreviewCache: PagePreviewCache,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getMergedChaptersByMangaId: GetMergedChaptersByMangaId,
    private val getManga: GetManga,
    private val sourceManager: SourceManager,
) {

    suspend fun await(manga: Manga, source: Source, page: Int, refresh: Boolean = false): Result {
        if (manga.source == MERGED_SOURCE_ID) {
            return awaitMerged(manga, page, refresh)
        }
        @Suppress("NAME_SHADOWING")
        val source = source.getMainSource<PagePreviewSource>() ?: return Result.Unused
        val chapters = getChaptersByMangaId.await(manga.id).sortedByDescending { it.sourceOrder }
        val chapterIds = chapters.map { it.id }
        return try {
            val pagePreviews = if (refresh) {
                source.getPagePreviewList(manga.toSManga(), chapters.map { it.toSChapter() }, page).also {
                    pagePreviewCache.putPageListToCache(manga, chapterIds, it)
                }
            } else {
                try {
                    pagePreviewCache.getPageListFromCache(manga, chapterIds, page)
                } catch (_: Exception) {
                    source.getPagePreviewList(manga.toSManga(), chapters.map { it.toSChapter() }, page).also {
                        pagePreviewCache.putPageListToCache(manga, chapterIds, it)
                    }
                }
            }
            Result.Success(
                pagePreviews.pagePreviews.map {
                    PagePreview(it.index, it.imageUrl, source.id, it.cacheKey, it.chapterUrl, it.chapterPage)
                },
                pagePreviews.hasNextPage,
                pagePreviews.pagePreviewPages,
            )
            // KMK -->
            // Throwable, not Exception: an Error from the source (TODO(), a class missing from the app) would crash the
            // app. Only its message is shown, so log its stack trace.
        } catch (e: Throwable) {
            if (e is Error) {
                xLogE("Page previews failed in ${source.name} (${source.lang}, ${source.id})", e)
            }
            // KMK <--
            Result.Error(e)
        }
    }

    private suspend fun awaitMerged(manga: Manga, page: Int, refresh: Boolean): Result {
        val mergedChapters = getMergedChaptersByMangaId.await(manga.id)
        if (mergedChapters.isEmpty()) return Result.Unused
        return try {
            val entries = mergedChapters
                .groupBy { it.mangaId }
                .mapNotNull { (entryMangaId, entryChapters) ->
                    val entryManga = getManga.await(entryMangaId) ?: return@mapNotNull null
                    val previewSource = sourceManager.getOrStub(entryManga.source)
                        .getMainSource<PagePreviewSource>() ?: return@mapNotNull null
                    val chapters = entryChapters.sortedByDescending { it.sourceOrder }
                    val chapterIds = chapters.map { it.id }
                    val cached = if (refresh) null else runCatching { pagePreviewCache.getPageListFromCache(entryManga, chapterIds, page) }.getOrNull()
                    // The total page count belongs to the gallery, not to a page, so a cached page
                    // can rule the entry out of later pages without fetching them
                    val pageCount = cached?.pagePreviewPages
                        ?: if (page > 1) {
                            runCatching { pagePreviewCache.getPageListFromCache(entryManga, chapterIds, 1) }.getOrNull()?.pagePreviewPages
                        } else {
                            null
                        }
                    if (pageCount != null && page > pageCount) return@mapNotNull null
                    val pagePreviews = cached
                        ?: previewSource.getPagePreviewList(entryManga.toSManga(), chapters.map { it.toSChapter() }, page)
                            .also {
                                // KUN -->
                                runCatching { pagePreviewCache.putPageListToCache(entryManga, chapterIds, it) }
                                // KUN <--
                            }
                    EntryPreviews(previewSource.id, pagePreviews, chapters.minByOrNull { it.sourceOrder }?.url)
                }
            if (entries.isEmpty()) return Result.Unused
            // Entries whose previews fit in fewer pages stop contributing once the current page passes them
            val included = entries.filter { entry ->
                val pageCount = entry.pagePreviews.pagePreviewPages
                pageCount == null || page <= pageCount
            }
            var nextIndex = 1
            val previews = included.flatMap { entry ->
                entry.pagePreviews.pagePreviews.map { info ->
                    PagePreview(
                        index = nextIndex++,
                        imageUrl = info.imageUrl,
                        source = entry.sourceId,
                        cacheKey = info.cacheKey,
                        chapterUrl = info.chapterUrl ?: entry.firstChapterUrl,
                        chapterPage = info.chapterPage ?: info.index,
                    )
                }
            }
            Result.Success(
                previews,
                included.any { it.pagePreviews.hasNextPage },
                included.mapNotNull { it.pagePreviews.pagePreviewPages }.maxOrNull(),
            )
            // KUN -->
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            if (e is Error) {
                xLogE("Merged page previews failed for ${manga.title} (${manga.id})", e)
            }
            Result.Error(e)
        }
        // KUN <--
    }

    private data class EntryPreviews(
        val sourceId: Long,
        val pagePreviews: PagePreviewPage,
        val firstChapterUrl: String?,
    )

    sealed class Result {
        data object Unused : Result()
        data class Success(
            val pagePreviews: List<PagePreview>,
            val hasNextPage: Boolean,
            val pageCount: Int?,
        ) : Result()
        data class Error(val error: Throwable) : Result()
    }
}
