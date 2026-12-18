// SPDX-License-Identifier: Apache-2.0
package komikun.entryfixes

import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount

/**
 * The duplicate-dialog snapshot logic shared by every "possible duplicates" host.
 *
 * The dialog only ever holds a snapshot of the candidates, so removing one must unfavorite that
 * candidate (and never the entry being added) and filter it out of the snapshot afterwards.
 */
object DuplicateEntryFixes {

    fun canRemove(target: Manga, candidate: Manga): Boolean = candidate.id != target.id

    fun withoutDuplicate(
        duplicates: List<MangaWithChapterCount>,
        target: Manga,
        removed: Manga,
    ): List<MangaWithChapterCount> {
        if (!canRemove(target, removed)) return duplicates
        return duplicates.filterNot { it.manga.id == removed.id }
    }

    /**
     * Runs [unfavorite] for [candidate] only when it is not [target], then returns the remaining
     * snapshot. [unfavorite] returning `false` leaves both the library and the snapshot untouched.
     */
    suspend fun removeDuplicate(
        duplicates: List<MangaWithChapterCount>,
        target: Manga,
        candidate: Manga,
        unfavorite: suspend (Manga) -> Boolean,
    ): DuplicateRemovalResult {
        if (!canRemove(target, candidate)) {
            return DuplicateRemovalResult(duplicates = duplicates, removed = false)
        }
        if (!unfavorite(candidate)) {
            return DuplicateRemovalResult(duplicates = duplicates, removed = false)
        }
        return DuplicateRemovalResult(
            duplicates = duplicates.filterNot { it.manga.id == candidate.id },
            removed = true,
        )
    }

    fun continuation(
        remaining: List<MangaWithChapterCount>,
        bulk: Boolean,
        currentIdx: Int = 0,
    ): DuplicateRemovalContinuation {
        return when {
            remaining.isNotEmpty() -> DuplicateRemovalContinuation.Stay
            bulk -> DuplicateRemovalContinuation.ContinueBulk(currentIdx + 1)
            else -> DuplicateRemovalContinuation.Dismiss
        }
    }
}

data class DuplicateRemovalResult(
    val duplicates: List<MangaWithChapterCount>,
    val removed: Boolean,
)

sealed interface DuplicateRemovalContinuation {
    data object Stay : DuplicateRemovalContinuation
    data object Dismiss : DuplicateRemovalContinuation
    data class ContinueBulk(val nextStartIndex: Int) : DuplicateRemovalContinuation
}
