package exh.md.follows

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
import exh.source.ExhPreferences
import komikun.titlefilter.TitleFilterPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import mihon.core.metro.AppCoroutineScope
import mihon.domain.source.interactor.UpdateMangaFromRemote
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
import tachiyomi.domain.source.repository.SourcePagingSource
import tachiyomi.domain.source.service.SourceManager

@AssistedInject
class MangaDexFollowsViewModel(
    @Assisted sourceId: Long,
    sourceManager: SourceManager,
    sourcePreferences: SourcePreferences,
    libraryPreferences: LibraryPreferences,
    coverCache: CoverCache,
    getRemoteManga: GetRemoteManga,
    checkDuplicateLibraryManga: CheckDuplicateLibraryManga,
    getCategories: GetCategories,
    setMangaCategories: SetMangaCategories,
    setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags,
    getManga: GetManga,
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
    sourceId = sourceId,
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
        fun create(sourceId: Long): MangaDexFollowsViewModel
    }

    override fun createSourcePagingSource(source: Source, query: String, filters: FilterList): SourcePagingSource {
        return MangaDexFollowsPagingSource(/* KMK --> */ source /* KMK <-- */)
    }

    override fun Flow<Manga>.combineMetadata(metadata: RaisedSearchMetadata?): Flow<Pair<Manga, RaisedSearchMetadata?>> {
        return map { it to metadata }
    }

    init {
        updateState { it.copy(filterable = false) }
    }
}
