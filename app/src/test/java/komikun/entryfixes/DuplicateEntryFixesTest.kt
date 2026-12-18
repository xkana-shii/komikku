// SPDX-License-Identifier: Apache-2.0
package komikun.entryfixes

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount

class DuplicateEntryFixesTest {

    private val target = manga(1L)
    private val candidateA = manga(2L)
    private val candidateB = manga(3L)
    private val duplicates = listOf(duplicate(candidateA), duplicate(candidateB))

    @Test
    fun `removing a candidate unfavorites only that candidate and filters it from the snapshot`() = runTest {
        val unfavorited = mutableListOf<Long>()

        val result = DuplicateEntryFixes.removeDuplicate(duplicates, target, candidateA) { manga ->
            unfavorited += manga.id
            true
        }

        unfavorited shouldBe listOf(candidateA.id)
        result.removed shouldBe true
        result.duplicates.map { it.manga.id } shouldBe listOf(candidateB.id)
    }

    @Test
    fun `the target being added is never unfavorited or filtered out`() = runTest {
        val unfavorited = mutableListOf<Long>()
        val snapshot = listOf(duplicate(target), duplicate(candidateA))

        val result = DuplicateEntryFixes.removeDuplicate(snapshot, target, target) { manga ->
            unfavorited += manga.id
            true
        }

        unfavorited shouldBe emptyList()
        result.removed shouldBe false
        result.duplicates shouldBe snapshot
    }

    @Test
    fun `a failed unfavorite leaves the snapshot untouched`() = runTest {
        val unfavorited = mutableListOf<Long>()

        val result = DuplicateEntryFixes.removeDuplicate(duplicates, target, candidateA) { manga ->
            unfavorited += manga.id
            false
        }

        unfavorited shouldBe listOf(candidateA.id)
        result.removed shouldBe false
        result.duplicates shouldBe duplicates
    }

    @Test
    fun `removing the last single-target duplicate dismisses while others keep the dialog open`() {
        DuplicateEntryFixes.continuation(emptyList(), bulk = false) shouldBe DuplicateRemovalContinuation.Dismiss
        DuplicateEntryFixes.continuation(listOf(duplicate(candidateB)), bulk = false) shouldBe DuplicateRemovalContinuation.Stay
    }

    @Test
    fun `removing the last bulk duplicate continues from the next selection index`() {
        val continuation = DuplicateEntryFixes.continuation(
            remaining = emptyList(),
            bulk = true,
            currentIdx = 4,
        )

        continuation shouldBe DuplicateRemovalContinuation.ContinueBulk(nextStartIndex = 5)
        DuplicateEntryFixes.continuation(
            listOf(duplicate(candidateB)),
            bulk = true,
            currentIdx = 4,
        ) shouldBe DuplicateRemovalContinuation.Stay
    }

    private fun manga(id: Long) = Manga.create().copy(
        id = id,
        source = 1L,
        url = "/manga/$id",
        ogTitle = "Manga $id",
        favorite = true,
    )

    private fun duplicate(manga: Manga) = MangaWithChapterCount(manga = manga, chapterCount = 1L)
}
