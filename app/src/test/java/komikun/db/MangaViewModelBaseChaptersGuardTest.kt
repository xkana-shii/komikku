package komikun.db

import eu.kanade.tachiyomi.ui.manga.baseMangaAndChaptersFlow
import exh.source.MERGED_SOURCE_ID
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import java.io.File

/**
 * `baseMangaAndChapters` used to combine the entry's own chapters with a merged-chapters query for
 * every entry, so opening any non-merged manga subscribed the merge queries (and paid for their
 * emissions) even though the result was discarded. The merged query must only be subscribed from
 * the merged-source branch of `flatMapLatest`, while the entry's own manga/chapter flow remains
 * upstream of it.
 */
class MangaViewModelBaseChaptersGuardTest {

    private val source: String =
        File("src/main/java/eu/kanade/tachiyomi/ui/manga/MangaViewModel.kt").readText()

    @Test
    fun `a non-merged entry emits its own chapters without subscribing to merged chapters`() = runTest {
        val manga = Manga.create().copy(id = 1L, source = 2L)
        val firstChapter = chapter(id = 10L)
        val secondChapter = chapter(id = 11L)
        val own = MutableStateFlow(manga to listOf(firstChapter))
        var mergedSubscriptions = 0
        val flow = baseMangaAndChaptersFlow(
            defaultChapterFlagsJob = completedJob(),
            mergedSourceId = MERGED_SOURCE_ID,
            subscribeMangaAndChapters = { own },
            subscribeMergedChapters = {
                mergedSubscriptions++
                flowOf(listOf(chapter(id = 99L)))
            },
        )
        val emissions = mutableListOf<Pair<Manga, List<Chapter>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            flow.collect { emissions += it }
        }
        runCurrent()

        mergedSubscriptions shouldBe 0
        emissions shouldContainExactly listOf(manga to listOf(firstChapter))

        // Manga and chapter updates on the entry's own stream still emit.
        val updatedManga = manga.copy(ogTitle = "Updated")
        own.value = updatedManga to listOf(secondChapter)
        runCurrent()

        mergedSubscriptions shouldBe 0
        emissions shouldContainExactly listOf(
            manga to listOf(firstChapter),
            updatedManga to listOf(secondChapter),
        )
        job.cancel()
    }

    @Test
    fun `a merged entry maps merged chapters and follows their updates`() = runTest {
        val manga = Manga.create().copy(id = 1L, source = MERGED_SOURCE_ID)
        val ownChapter = chapter(id = 10L)
        val own = MutableStateFlow(manga to listOf(ownChapter))
        val mergedFirst = chapter(id = 20L)
        val mergedSecond = chapter(id = 21L)
        val merged = MutableStateFlow(listOf(mergedFirst))
        var mergedSubscriptions = 0
        val flow = baseMangaAndChaptersFlow(
            defaultChapterFlagsJob = completedJob(),
            mergedSourceId = MERGED_SOURCE_ID,
            subscribeMangaAndChapters = { own },
            subscribeMergedChapters = {
                mergedSubscriptions++
                merged
            },
        )
        val emissions = mutableListOf<Pair<Manga, List<Chapter>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            flow.collect { emissions += it }
        }
        runCurrent()

        mergedSubscriptions shouldBe 1
        // Mapping the entry's own chapters here instead of the merged ones would fail this assertion.
        emissions shouldContainExactly listOf(manga to listOf(mergedFirst))

        // Updates to the merged chapter stream emit without waiting for the entry's own stream.
        merged.value = listOf(mergedSecond)
        runCurrent()
        emissions shouldContainExactly listOf(
            manga to listOf(mergedFirst),
            manga to listOf(mergedSecond),
        )

        // A manga update on the entry's own stream re-subscribes the merged query and keeps the
        // merged chapters in the result.
        val updatedManga = manga.copy(ogTitle = "Updated")
        own.value = updatedManga to listOf(ownChapter)
        runCurrent()
        mergedSubscriptions shouldBe 2
        emissions shouldContainExactly listOf(
            manga to listOf(mergedFirst),
            manga to listOf(mergedSecond),
            updatedManga to listOf(mergedSecond),
        )
        job.cancel()
    }

    @Test
    fun `base chapters wait for default chapter flags before subscribing`() = runTest {
        val manga = Manga.create().copy(id = 1L, source = 2L)
        val own = MutableStateFlow(manga to emptyList<Chapter>())
        val flagsJob = Job()
        var subscribed = false
        val flow = baseMangaAndChaptersFlow(
            defaultChapterFlagsJob = flagsJob,
            mergedSourceId = MERGED_SOURCE_ID,
            subscribeMangaAndChapters = {
                subscribed = true
                own
            },
            subscribeMergedChapters = { error("a non-merged entry must not subscribe merged chapters") },
        )
        val emissions = mutableListOf<Pair<Manga, List<Chapter>>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            flow.collect { emissions += it }
        }
        runCurrent()

        subscribed shouldBe false
        emissions shouldBe emptyList()

        flagsJob.complete()
        runCurrent()

        subscribed shouldBe true
        emissions shouldContainExactly listOf(manga to emptyList<Chapter>())
        job.cancel()
    }

    @Test
    fun `view model routes merged chapters only through the merged source branch`() {
        val block = source
            .substringAfter("private val baseMangaAndChapters")
            .substringBefore(".onEach")
            .replace(Regex("\\s+"), " ")

        block.contains("baseMangaAndChaptersFlow(") shouldBe true
        block.contains("defaultChapterFlagsJob = defaultChapterFlagsJob") shouldBe true
        block.contains("mergedSourceId = MERGED_SOURCE_ID") shouldBe true
        block.contains(
            "subscribeMangaAndChapters = { getMangaAndChapters.subscribe(mangaId, applyFilter = true) }",
        ) shouldBe true
        block.contains(
            "subscribeMergedChapters = { getMergedChaptersByMangaId.subscribe(mangaId, true, applyFilter = true) }",
        ) shouldBe true
        block.contains("combine(") shouldBe false
        Regex("getMergedChaptersByMangaId").findAll(block).count() shouldBe 1
    }

    private fun completedJob(): Job = Job().apply { complete() }

    private fun chapter(id: Long): Chapter = Chapter.create().copy(id = id, mangaId = 1L)
}
