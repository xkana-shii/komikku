package exh.recs

import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.manga.interactor.CheckDuplicateLibraryManga
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.interactor.GetExhSavedSearch
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.interactor.ToggleIncognito
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel
import exh.metadata.metadata.RaisedSearchMetadata
import exh.recs.sources.RECOMMENDS_SOURCE
import exh.recs.sources.RecommendationPagingSource
import exh.recs.sources.RecommendationSource
import exh.recs.sources.StaticResultPagingSource
import exh.source.ExhPreferences
import komikun.titlefilter.TitleFilterPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import mihon.core.metro.AppCoroutineScope
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.interactor.CountFeedSavedSearchBySourceId
import tachiyomi.domain.source.interactor.DeleteSavedSearchById
import tachiyomi.domain.source.interactor.GetRemoteManga
import tachiyomi.domain.source.interactor.GetSavedSearchById
import tachiyomi.domain.source.interactor.InsertFeedSavedSearch
import tachiyomi.domain.source.interactor.InsertSavedSearch
import tachiyomi.domain.source.interactor.ReorderSavedSearch
import tachiyomi.domain.source.interactor.UpdateSavedSearch
import tachiyomi.domain.source.interactor.UpsertSavedSearch
import tachiyomi.domain.source.service.SourceManager

@AssistedInject
class BrowseRecommendsViewModel(
    @Assisted private val args: BrowseRecommendsArgs,
    private val getManga: GetManga,
    sourceManager: SourceManager,
    sourcePreferences: SourcePreferences,
    libraryPreferences: LibraryPreferences,
    coverCache: CoverCache,
    getRemoteManga: GetRemoteManga,
    checkDuplicateLibraryManga: CheckDuplicateLibraryManga,
    getCategories: GetCategories,
    setMangaCategories: SetMangaCategories,
    setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags,
    updateManga: UpdateManga,
    addTracks: AddTracks,
    getIncognitoState: GetIncognitoState,
    updateMangaFromRemote: UpdateMangaFromRemote,
    toggleIncognito: ToggleIncognito,
    extensionManager: ExtensionManager,
    exhPreferences: ExhPreferences,
    uiPreferences: UiPreferences,
    deleteSavedSearchById: DeleteSavedSearchById,
    insertSavedSearch: InsertSavedSearch,
    getSavedSearchById: GetSavedSearchById,
    updateSavedSearch: UpdateSavedSearch,
    upsertSavedSearch: UpsertSavedSearch,
    countFeedSavedSearchBySourceId: CountFeedSavedSearchBySourceId,
    insertFeedSavedSearch: InsertFeedSavedSearch,
    reorderSavedSearch: ReorderSavedSearch,
    getExhSavedSearch: GetExhSavedSearch,
    // KUN -->
    titleFilterPreferences: TitleFilterPreferences,
    // KUN <--
    @AppCoroutineScope private val appScope: CoroutineScope,
) : BrowseSourceViewModel(
    sourceId = when (args) {
        is BrowseRecommendsArgs.SingleSourceManga -> args.sourceId
        is BrowseRecommendsArgs.MergedSourceMangas -> args.results.recAssociatedSourceId ?: RECOMMENDS_SOURCE
    },
    listingQuery = null,
    filtersJson = null,
    savedSearch = null,
    // KUN -->
    titleDerived = false,
    // KUN <--
    appScope = appScope,
    sourceManager = sourceManager,
    sourcePreferences = sourcePreferences,
    libraryPreferences = libraryPreferences,
    coverCache = coverCache,
    getRemoteManga = getRemoteManga,
    checkDuplicateLibraryManga = checkDuplicateLibraryManga,
    getCategories = getCategories,
    setMangaCategories = setMangaCategories,
    setMangaDefaultChapterFlags = setMangaDefaultChapterFlags,
    getManga = getManga,
    updateManga = updateManga,
    addTracks = addTracks,
    getIncognitoState = getIncognitoState,
    updateMangaFromRemote = updateMangaFromRemote,
    toggleIncognito = toggleIncognito,
    extensionManager = extensionManager,
    exhPreferences = exhPreferences,
    uiPreferences = uiPreferences,
    deleteSavedSearchById = deleteSavedSearchById,
    insertSavedSearch = insertSavedSearch,
    getSavedSearchById = getSavedSearchById,
    updateSavedSearch = updateSavedSearch,
    upsertSavedSearch = upsertSavedSearch,
    countFeedSavedSearchBySourceId = countFeedSavedSearchBySourceId,
    insertFeedSavedSearch = insertFeedSavedSearch,
    reorderSavedSearch = reorderSavedSearch,
    getExhSavedSearch = getExhSavedSearch,
    // KUN -->
    titleFilterPreferences = titleFilterPreferences,
    // KUN <--
) {

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(args: BrowseRecommendsArgs): BrowseRecommendsViewModel
    }

    private var manga: Manga? = null

    init {
        viewModelScope.launchIO {
            manga = when (args) {
                is BrowseRecommendsArgs.SingleSourceManga -> getManga.await(args.mangaId)
                is BrowseRecommendsArgs.MergedSourceMangas -> null
            }
        }
    }

    val recommendationPagingSource: RecommendationPagingSource
        get() = when (args) {
            is BrowseRecommendsArgs.MergedSourceMangas -> StaticResultPagingSource(args.results)
            is BrowseRecommendsArgs.SingleSourceManga -> RecommendationPagingSource.createSources(
                manga ?: runBlocking(Dispatchers.IO) { getManga.await(args.mangaId)!! },
                // KMK -->
                RecommendationSource(sourceId),
                // KMK <--
            ).first {
                it::class.qualifiedName == args.recommendationSourceName
            }
        }

    override fun createSourcePagingSource(source: Source, query: String, filters: FilterList) = recommendationPagingSource

    override fun Flow<Manga>.combineMetadata(metadata: RaisedSearchMetadata?): Flow<Pair<Manga, RaisedSearchMetadata?>> {
        // Overridden to prevent our custom metadata from being replaced from a cache
        return flatMapLatest { manga -> flowOf(manga to metadata) }
    }

    init {
        updateState { it.copy(filterable = false) }
    }
}
