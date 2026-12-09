package eu.kanade.domain.chapter.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tachiyomi.domain.chapter.repository.ChapterRepository

@Inject
class GetAvailableScanlators(
    private val repository: ChapterRepository,
) {

    suspend fun await(mangaId: Long): Set<String> {
        return repository.getScanlatorsByMangaId(mangaId).toSet()
    }

    fun subscribe(mangaId: Long): Flow<Set<String>> {
        return repository.getScanlatorsByMangaIdAsFlow(mangaId)
            .map { it.toSet() }
    }

    // KUN -->
    // Upstream 27cee4dfc3 dropped this: a chapter's scanlator is now stored as an empty string rather
    // than null, so the plain source only needs `toSet()`. The merged-source scanlators below still
    // come back from a join that can yield blanks, and the merged filter lists them as such.
    private fun List<String>.cleanupAvailableScanlators(): Set<String> {
        return mapNotNull { it.ifBlank { null } }.toSet()
    }
    // KUN <--

    // SY -->
    suspend fun awaitMerge(mangaId: Long): Set<String> {
        return repository.getScanlatorsByMergeId(mangaId)
            .cleanupAvailableScanlators()
    }

    fun subscribeMerge(mangaId: Long): Flow<Set<String>> {
        return repository.getScanlatorsByMergeIdAsFlow(mangaId)
            .map { it.cleanupAvailableScanlators() }
    }
    // SY <--
}
