package tachiyomi.domain.history.interactor

import dev.zacsweers.metro.Inject
import exh.source.MERGED_SOURCE_ID
import exh.source.isEhBasedManga
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.ChapterVisibility
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import kotlin.math.max

@Inject
class GetNextChapters(
    private val getChaptersByMangaId: GetChaptersByMangaId,
    // SY -->
    private val getMergedChaptersByMangaId: GetMergedChaptersByMangaId,
    // SY <--
    private val getManga: GetManga,
    // KNS -->
    private val chapterVisibility: ChapterVisibility,
    // KNS <--
    // KMK -->
    private val getChapter: GetChapter,
    // KMK <--
) {

    suspend fun await(mangaId: Long, onlyUnread: Boolean = true): List<Chapter> {
        val manga = getManga.await(mangaId) ?: return emptyList()
        // KNS --> Keep one manga snapshot through continuation and filtering.
        return await(mangaId, manga, onlyUnread)
    }

    private suspend fun await(mangaId: Long, manga: Manga, onlyUnread: Boolean): List<Chapter> {
        // KNS <--

        // SY -->
        if (manga.source == MERGED_SOURCE_ID) {
            val chapters = getMergedChaptersByMangaId.await(mangaId, applyFilter = true)
                .sortedWith(getChapterSort(manga, sortDescending = false))
                // KNS -->
                .let { chapterVisibility.visibleChapters(manga, it) }
            // KNS <--

            return if (onlyUnread) {
                chapters.filterNot { it.read }
            } else {
                chapters
            }
        }
        if (manga.isEhBasedManga()) {
            val chapters = getChaptersByMangaId.await(mangaId, applyFilter = true)
                .sortedWith(getChapterSort(manga, sortDescending = false))

            return if (onlyUnread) {
                chapters.takeLast(1).takeUnless { it.firstOrNull()?.read == true }.orEmpty()
            } else {
                chapters
            }
        }
        // SY <--

        val chapters = getChaptersByMangaId.await(mangaId, applyFilter = true)
            .sortedWith(getChapterSort(manga, sortDescending = false))
            // KNS -->
            .let { filtered ->
                // Blacklist entries whose URL changed resolve against the complete chapter list.
                val all = if (manga.blacklistedChapters.isNotEmpty()) {
                    getChaptersByMangaId.await(mangaId, applyFilter = false)
                } else {
                    filtered
                }
                chapterVisibility.visibleChapters(manga, filtered, all)
            }
        // KNS <--

        return if (onlyUnread) {
            chapters.filterNot { it.read }
        } else {
            chapters
        }
    }

    suspend fun await(
        mangaId: Long,
        fromChapterId: Long,
        onlyUnread: Boolean = true,
    ): List<Chapter> {
        // KNS -->
        // History can point at a chapter that is now hidden (blacklisted, or a Smart Merge duplicate).
        // It is not in the visible list, and indexOfFirst's -1 used to restart from the first chapter.
        // Resolve where it sits in the complete list instead; the history record itself is untouched.
        val manga = getManga.await(mangaId) ?: return emptyList()
        var startId = fromChapterId
        if (chapterVisibility.hasRules(manga)) {
            val visible = await(mangaId, manga, onlyUnread = false)
            val ordered = if (manga.source == MERGED_SOURCE_ID) {
                getMergedChaptersByMangaId.await(mangaId, applyFilter = false)
            } else {
                getChaptersByMangaId.await(mangaId, applyFilter = false)
            }.sortedWith(getChapterSort(manga, sortDescending = false))
            when (val start = chapterVisibility.startFor(manga, fromChapterId, ordered, visible)) {
                is ChapterVisibility.Start.Representative -> startId = start.chapterId
                is ChapterVisibility.Start.After -> {
                    // The hidden chapter counts as passed: continue with the next visible one.
                    val next = visible.dropWhile { it.id != start.chapterId }
                    return if (onlyUnread) next.filterNot { it.read } else next
                }
                ChapterVisibility.Start.End -> return emptyList()
                else -> {}
            }
        }
        // KNS <--
        val chapters = await(mangaId, manga, onlyUnread)
        val currChapterIndex = chapters.indexOfFirst {
            it.id == /* KNS --> */ startId /* KNS <-- */
        }
        // KMK -->
        if (currChapterIndex == -1) {
            val filteredChapters = if (onlyUnread) await(mangaId, manga, onlyUnread = false) else chapters
            val fromChapterIndex = filteredChapters.indexOfFirst { it.id == startId }
            if (fromChapterIndex != -1) {
                val nextChapterIds = filteredChapters.drop(fromChapterIndex + 1).mapTo(HashSet()) { it.id }
                return chapters.filter { it.id in nextChapterIds }
            }
            getChaptersAfterHiddenChapter(mangaId, manga, startId, chapters, filteredChapters)?.let { return it }
        }
        // KMK <--
        val nextChapters = chapters.subList(max(0, currChapterIndex), chapters.size)

        if (onlyUnread) {
            return nextChapters
        }

        // The "next chapter" is either:
        // - The current chapter if it isn't completely read
        // - The chapters after the current chapter if the current one is completely read
        val fromChapter = chapters.getOrNull(currChapterIndex)
        // KMK -->
        // Resume from the first unread chapter when the current one can't be found, e.g. it was deleted
        if (currChapterIndex == -1) {
            // An E-Hentai manga's chapters are versions of the gallery, so only the latest one is worth resuming
            // KNS --> Reuse the manga loaded above; a second lookup can differ during a refresh.
            if (manga.isEhBasedManga()) return chapters.takeLast(1).filterNot { it.read }
            // KNS <--
            return nextChapters.dropWhile { it.read }
        }
        // KMK <--
        return if (fromChapter != null && !fromChapter.read) {
            nextChapters
        } else {
            nextChapters.drop(1)
        }
    }

    // KMK -->
    /**
     * Handles a [fromChapterId] that the chapter filters hide, e.g. a chapter whose scanlator was excluded or that the
     * bookmark filter hides. Returns the chapters of [chapters] that sort after it, plus other scanlators' copies of it
     * (same chapter number) when it isn't completely read.
     *
     * [filteredChapters] holds all the filtered chapters, which [fromChapterId] is missing from. It is empty when the
     * query failed (only unread [chapters] come from the same list) or every chapter is filtered out.
     *
     * Returns null to keep the default behavior when the chapter can't be found or [filteredChapters] is empty.
     */
    private suspend fun getChaptersAfterHiddenChapter(
        mangaId: Long,
        // KNS -->
        manga: Manga,
        // KNS <--
        fromChapterId: Long,
        chapters: List<Chapter>,
        filteredChapters: List<Chapter>,
    ): List<Chapter>? {
        val fromChapter = getChapter.await(fromChapterId) ?: return null
        if (filteredChapters.isEmpty()) return null

        val storedSourceOrders = if (manga.source == MERGED_SOURCE_ID) {
            getMergedChaptersByMangaId.await(mangaId, dedupe = false, applyFilter = true)
                .associate { it.id to it.sourceOrder }
        } else {
            emptyMap()
        }
        return HiddenChapterOrder(manga, fromChapter, storedSourceOrders).chaptersAfter(chapters)
    }
    // KMK <--
}

// KMK -->
/**
 * Places chapters relative to [fromChapter], a chapter that the filters hide from [manga]'s chapter list.
 * [storedSourceOrders] holds a merged manga's stored source order, which deduping can rewrite.
 */
private class HiddenChapterOrder(
    manga: Manga,
    private val fromChapter: Chapter,
    private val storedSourceOrders: Map<Long, Long>,
) {
    private val isMerged = manga.source == MERGED_SOURCE_ID
    private val isSourceSort = manga.sorting == Manga.CHAPTER_SORTING_SOURCE
    private val chapterSort = getChapterSort(manga, sortDescending = false)

    fun chaptersAfter(chapters: List<Chapter>): List<Chapter> {
        val nextChapters = chapters.filter(::isAfter)

        // Order tied chapters the same way. A merged manga sorted by source order keeps its merged order.
        if (isMerged && isSourceSort) return nextChapters
        val resultSort = Comparator(chapterSort).thenBy { it.chapterNumber }
        return nextChapters.sortedWith(if (isMerged) resultSort else resultSort.thenByDescending { it.sourceOrder })
    }

    /**
     * Other scanlators' copies of [fromChapter] (same chapter number) count as after it when it isn't completely read.
     * Ties (e.g. unknown upload dates) are broken by chapter number, then by source order. Chapters still tied can't be
     * placed after it.
     */
    private fun isAfter(chapter: Chapter): Boolean {
        if (chapter.isRecognizedNumber && chapter.chapterNumber == fromChapter.chapterNumber) return !fromChapter.read
        var order = if (isSourceSort) compareSourceOrder(chapter) else chapterSort(chapter, fromChapter)
        if (order == 0) order = chapter.chapterNumber.compareTo(fromChapter.chapterNumber)
        if (order == 0 && !isSourceSort) order = compareSourceOrder(chapter)
        return order > 0
    }

    /** Compares the stored source order, which lists the first chapter last and only compares within one entry. */
    private fun compareSourceOrder(chapter: Chapter): Int {
        if (chapter.mangaId != fromChapter.mangaId) return 0
        return fromChapter.sourceOrder.compareTo(storedSourceOrders[chapter.id] ?: chapter.sourceOrder)
    }
}
// KMK <--
