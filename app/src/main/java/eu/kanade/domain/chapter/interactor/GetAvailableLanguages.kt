package eu.kanade.domain.chapter.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tachiyomi.domain.chapter.repository.ChapterRepository

@Inject
class GetAvailableLanguages(
    private val repository: ChapterRepository,
) {

    fun subscribe(mangaId: Long): Flow<Set<String>> {
        return repository.getLanguagesByMangaIdAsFlow(mangaId)
            .map { it.toSet() }
    }

    // KNS -->
    /** The languages of every entry a merge holds. */
    fun subscribeMerge(mergeId: Long): Flow<Set<String>> {
        return repository.getLanguagesByMergeIdAsFlow(mergeId)
            .map { it.toSet() }
    }
    // KNS <--
}
