package eu.kanade.tachiyomi.ui.history

import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.interactor.GetFirstReadableChapter
import kotlinx.coroutines.ensureActive
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.model.HistoryWithRelations
import kotlin.coroutines.coroutineContext

// KNS -->
/**
 * What reselecting the History tab opens: the first chapter worth reading, walking the History the tab
 * shows (already searched, filtered, one row per manga, newest first) until one is found.
 *
 * A manga resumes its last chapter when that one is unfinished, otherwise its next unread chapter
 * under the manga's chapter rules (filters, blacklist, Smart Merge, merged sources, E-Hentai versions).
 * Read chapters are never reopened, nor are chapters opened that their source still locks and that aren't
 * downloaded; a manga with nothing left is passed over, and only when every
 * manga is exhausted is there nothing to open. Nothing is written while searching.
 *
 * Manga whose (visibility-aware) counts say every chapter is read and whose last chapter is read are
 * skipped without a chapter query, so the walk costs a query only for manga that may have something
 * left, and it stops at the first hit. Cancelling the caller stops the walk between manga.
 */
@Inject
class HistoryContinuation(
    private val getNextChapters: GetNextChapters,
    private val getFirstReadableChapter: GetFirstReadableChapter,
) {
    suspend fun find(history: List<HistoryWithRelations>): Chapter? {
        for (entry in history) {
            coroutineContext.ensureActive()
            if (entry.read && entry.unreadCount <= 0) continue
            val next = runCatching {
                getNextChapters.await(entry.mangaId, entry.chapterId, onlyUnread = false)
            }.getOrNull() ?: continue
            getFirstReadableChapter.await(next.filterNot { it.read })?.let { return it }
        }
        return null
    }
}
// KNS <--
