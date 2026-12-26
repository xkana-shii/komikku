package eu.kanade.tachiyomi.ui.browse.source.globalsearch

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
import komikun.titlefilter.TitleFilterPreferences
import komikun.titlefilter.TitleFilterSearch
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.source.service.SourceManager

@AssistedInject
class GlobalSearchViewModel(
    @Assisted initialQuery: String,
    @Assisted initialExtensionFilter: String?,
    // SY -->
    @Assisted initialCategoryId: Long?,
    // SY <--
    // KUN -->
    @Assisted titleDerived: Boolean,
    @Assisted titleFilterSourceId: Long?,
    // KUN <--
    sourcePreferences: SourcePreferences,
    sourceManager: SourceManager,
    extensionManager: ExtensionManager,
    networkToLocalManga: NetworkToLocalManga,
    getManga: GetManga,
    preferences: SourcePreferences,
    // SY -->
    sourceCategoryRepository: SourceCategoryRepository,
    // SY <--
    // KUN -->
    titleFilterPreferences: TitleFilterPreferences,
    // KUN <--
    // KNS -->
    @Assisted restoredPlace: SearchPlace? = null,
    // KNS <--
) : SearchViewModel(
    // SY -->
    initialState = State(
        // KUN -->
        searchQuery = TitleFilterSearch.filterSourceQuery(
            query = initialQuery,
            sourceId = titleFilterSourceId,
            titleDerived = titleDerived,
            preferences = titleFilterPreferences,
        ) ?: initialQuery,
        // KUN <--
        // KNS -->
        categoryFilter = if (restoredPlace != null) restoredPlace.categoryId else initialCategoryId,
        // KNS <--
    ),
    // SY <--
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
        // SY -->
        fun create(
            initialQuery: String,
            initialExtensionFilter: String?,
            initialCategoryId: Long?,
            // KUN -->
            titleDerived: Boolean,
            titleFilterSourceId: Long?,
            // KUN <--
            // KNS -->
            restoredPlace: SearchPlace?,
            // KNS <--
        ): GlobalSearchViewModel
        // SY <--
    }

    init {
        extensionFilter = initialExtensionFilter
        // KNS -->
        if (restoredPlace != null) {
            placeToResume = restoredPlace
            updateSearchQuery(restoredPlace.query)
            search()
            restoredPlace.typedQuery?.let(::updateSearchQuery)
        } else {
            // KNS <--
            // SY -->
            if (initialQuery.isNotBlank() || !initialExtensionFilter.isNullOrBlank() || initialCategoryId != null) {
                // SY <--
                if (extensionFilter != null) {
                    // we're going to use custom extension filter instead
                    setSourceFilter(SourceFilter.All)
                } /* SY --> */ else if (initialCategoryId != null) {
                    // a category filter narrows the sources
                    setSourceFilter(SourceFilter.All)
                }
                // SY <--
                search()
            }
        }

        // KMK -->
        viewModelScope.launchIO {
            shouldPinnedSourcesHidden()
        }
        // KMK <--
    }

    override suspend fun getEnabledSources(): List<Source> {
        return super.getEnabledSources()
            .filter {
                state.value.sourceFilter != SourceFilter.PinnedOnly || /* KMK --> */ it.isPinned /* KMK <-- */
            }
    }
}
