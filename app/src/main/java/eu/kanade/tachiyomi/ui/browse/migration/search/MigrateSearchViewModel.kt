package eu.kanade.tachiyomi.ui.browse.migration.search

import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchViewModel
import komikun.titlefilter.TitleFilterPreferences
import komikun.titlefilter.TitleFilterSearch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.source.service.SourceManager

@AssistedInject
class MigrateSearchViewModel(
    @Assisted val mangaId: Long,
    sourcePreferences: SourcePreferences,
    extensionManager: ExtensionManager,
    networkToLocalManga: NetworkToLocalManga,
    getManga: GetManga,
    preferences: SourcePreferences,
    private val sourceManager: SourceManager,
    // SY -->
    sourceCategoryRepository: SourceCategoryRepository,
    // SY <--
    // KUN -->
    private val titleFilterPreferences: TitleFilterPreferences,
    // KUN <--
) : SearchViewModel(
    sourcePreferences = sourcePreferences,
    sourceManager = sourceManager,
    extensionManager = extensionManager,
    networkToLocalManga = networkToLocalManga,
    getManga = getManga,
    preferences = preferences,
    // SY -->
    sourceCategoryRepository = sourceCategoryRepository,
    // SY <--
) {
    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(mangaId: Long): MigrateSearchViewModel
    }

    // KUN -->
    /**
     * Migration search keeps the exact source row: a Hitomi-family favorite under another language
     * is a different entry to merge into, so it must not replace the result row.
     */
    override fun subscribeManga(initialManga: Manga): Flow<Manga?> =
        getManga.subscribe(initialManga.url, initialManga.source)
    // KUN <--

    private val migrationSources by lazy { sourcePreferences.migrationSources.get() }

    // KMK -->
    // Each source's place in the migration list, found once instead of with indexOf() on every comparison
    private val migrationSourceOrder by lazy {
        buildMap<Long, Int> { migrationSources.forEachIndexed { index, id -> getOrPut(id) { index } } }
    }
    // KMK <--

    override val sortComparator = { map: Map<Source, SearchItemResult> ->
        compareBy<Source>(
            { (map[it] as? SearchItemResult.Success)?.isEmpty ?: true },
            // KMK -->
            { migrationSourceOrder[it.id] ?: -1 },
            // KMK <--
        )
    }

    init {
        viewModelScope.launch {
            val manga = getManga.await(mangaId)!!
            updateState {
                it.copy(
                    from = manga,
                    // KUN -->
                    searchQuery = TitleFilterSearch.filterSourceQuery(
                        query = manga.title,
                        sourceId = manga.source,
                        titleDerived = true,
                        preferences = titleFilterPreferences,
                    ) ?: manga.title,
                    // KUN <--
                )
            }
            search()

            // KMK -->
            shouldPinnedSourcesHidden()
            // KMK <--
        }
    }

    override suspend fun getEnabledSources(): List<Source> {
        return migrationSources.mapNotNull { sourceManager.get(it) }
    }
}
