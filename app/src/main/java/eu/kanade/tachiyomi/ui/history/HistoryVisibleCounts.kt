package eu.kanade.tachiyomi.ui.history

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.ensureActive
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.matchesLanguageFilter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.ChapterVisibility
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import kotlin.coroutines.coroutineContext

// KNS -->
/**
 * History counts under the app-wide chapter visibility rule. The History query counts every chapter;
 * for manga with a blacklist or Smart Scanlator Merge the total and read counts are recomputed from the
 * visible chapters (without excluded scanlators and respecting the manga's bookmark filter, like the
 * query does), so "unfinished" and the unread dot mean the same as in the chapter list. Entries without
 * a rule are returned as they are.
 *
 * The History query re-emits on every chapter write (each page of reading progress), so the result is
 * cached per manga: a manga is recomputed only when its row (rules, flags) or the query's own counts for
 * it change. The manga rows are read in one batched query, and chapters only for the manga that changed,
 * a chunk at a time, so a large History stays cheap after the first emission.
 */
@Inject
class HistoryVisibleCounts(
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val chapterVisibility: ChapterVisibility,
) {
    private data class Key(val manga: Manga, val total: Long, val read: Long)

    private val cache = HashMap<Long, Pair<Key, Pair<Long, Long>>>()

    /** Forgets every cached count, for when a rule outside the manga rows changes (the global Smart Merge switch). */
    fun invalidate() {
        cache.clear()
    }

    suspend fun apply(history: List<HistoryWithRelations>): List<HistoryWithRelations> {
        if (history.isEmpty()) return history
        val rawCounts = history.associate { it.mangaId to (it.totalCountCalculated to it.readCountCalculated) }
        val withRules = runCatching { mangaRepository.getMangaByIds(rawCounts.keys.toList()) }
            .getOrDefault(emptyList())
            .filter(chapterVisibility::hasRules)
        if (withRules.isEmpty()) return history

        val keys = withRules.associate { manga ->
            val (total, read) = rawCounts.getValue(manga.id)
            manga.id to Key(manga, total, read)
        }
        val stale = withRules.filter { cache[it.id]?.first != keys[it.id] }
        stale.chunked(CHUNK_SIZE).forEach { chunk ->
            coroutineContext.ensureActive()
            val ids = chunk.map { it.id }
            val chapters = chapterRepository.getChaptersByMangaIds(ids).groupBy(Chapter::mangaId)
            // Excluded scanlators are left out first, as the chapter list and the History query do; otherwise
            // Smart Merge could pick an excluded release as the visible one and report it unread.
            val excluded = mangaRepository.getExcludedScanlatorsByMangaIds(ids)
            val included = mangaRepository.getIncludedLanguagesByMangaIds(ids)
            chunk.forEach { manga ->
                val excludedScanlators = excluded[manga.id].orEmpty().toSet()
                val includedLanguages = included[manga.id].orEmpty().toSet()
                val listed = chapters[manga.id].orEmpty()
                    .filterNot { it.scanlator in excludedScanlators }
                    .filter { it.matchesLanguageFilter(includedLanguages) }
                val visible = chapterVisibility.visibleChapters(manga, listed)
                    .filter { it.matchesBookmarkFilter(manga) }
                cache[manga.id] = keys.getValue(manga.id) to (visible.size.toLong() to visible.count { it.read }.toLong())
            }
        }
        // Manga that left History or lost their rules would otherwise stay cached for the view model's life.
        cache.keys.retainAll(keys.keys)

        return history.map { item ->
            val (total, read) = cache[item.mangaId]?.second ?: return@map item
            item.copy(totalCountCalculated = total, readCountCalculated = read)
        }
    }

    private fun Chapter.matchesBookmarkFilter(manga: Manga): Boolean = when {
        manga.chapterFlags and Manga.CHAPTER_SHOW_NOT_BOOKMARKED != 0L -> !bookmark
        manga.chapterFlags and Manga.CHAPTER_SHOW_BOOKMARKED != 0L -> bookmark
        else -> true
    }

    companion object {
        /** Manga whose chapters are loaded together; bounds memory and SQLite's bind variables. */
        private const val CHUNK_SIZE = 200

        /** The History "unfinished manga" filter on the (possibly recomputed) counts; null = off. */
        fun filterUnfinished(history: List<HistoryWithRelations>, unfinished: Boolean?): List<HistoryWithRelations> =
            if (unfinished == null) {
                history
            } else {
                history.filter { (it.totalCountCalculated > it.readCountCalculated) == unfinished }
            }
    }
}
// KNS <--
