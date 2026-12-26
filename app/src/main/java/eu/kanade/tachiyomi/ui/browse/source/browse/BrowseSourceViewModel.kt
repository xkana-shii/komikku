package eu.kanade.tachiyomi.ui.browse.source.browse

import android.app.Application
import android.content.res.Configuration
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import androidx.paging.filter
import androidx.paging.map
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.core.preference.asState
import eu.kanade.domain.manga.interactor.CheckDuplicateLibraryManga
import eu.kanade.domain.manga.interactor.DuplicateCheck
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.SavedSearchFilters
import eu.kanade.domain.source.interactor.GetExhSavedSearch
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.source.interactor.ToggleIncognito
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.getFilterListOrEmpty
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.online.MetadataSource
import eu.kanade.tachiyomi.source.online.all.MangaDex
import eu.kanade.tachiyomi.util.removeCovers
import eu.kanade.tachiyomi.util.system.toast
import exh.log.xLogE
import exh.metadata.metadata.RaisedSearchMetadata
import exh.metadata.metadata.raiseMetadata
import exh.metadata.metadata.syMetadata
import exh.source.EH_PACKAGE
import exh.source.ExhPreferences
import exh.source.LOCAL_SOURCE_PACKAGE
import exh.source.getMainSource
import exh.source.isEhBasedSource
import komikun.entryfixes.DuplicateEntryFixes
import komikun.entryfixes.DuplicateRemovalContinuation
import komikun.titlefilter.TitleFilterPreferences
import komikun.titlefilter.TitleFilterSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.source.interactor.CountFeedSavedSearchBySourceId
import tachiyomi.domain.source.interactor.DeleteSavedSearchById
import tachiyomi.domain.source.interactor.GetRemoteManga
import tachiyomi.domain.source.interactor.GetSavedSearchById
import tachiyomi.domain.source.interactor.InsertFeedSavedSearch
import tachiyomi.domain.source.interactor.InsertSavedSearch
import tachiyomi.domain.source.interactor.ReorderSavedSearch
import tachiyomi.domain.source.interactor.UpdateSavedSearch
import tachiyomi.domain.source.interactor.UpsertSavedSearch
import tachiyomi.domain.source.model.EXHSavedSearch
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.SourcePagingSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import xyz.nulldev.ts.api.http.serializer.FilterSerializer
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import eu.kanade.tachiyomi.source.model.Filter as SourceModelFilter

@AssistedInject
open class BrowseSourceViewModel(
    /* KMK --> */
    @Assisted protected /* KMK <-- */ val sourceId: Long,
    @Assisted listingQuery: String?,
    // SY -->
    @Assisted filtersJson: String?,
    @Assisted savedSearch: Long?,
    // SY <--
    // KUN -->
    @Assisted private val titleDerived: Boolean,
    // KUN <--
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val sourceManager: SourceManager,
    sourcePreferences: SourcePreferences,
    private val libraryPreferences: LibraryPreferences,
    private val coverCache: CoverCache,
    private val getRemoteManga: GetRemoteManga,
    private val checkDuplicateLibraryManga: CheckDuplicateLibraryManga,
    private val getCategories: GetCategories,
    private val setMangaCategories: SetMangaCategories,
    private val setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags,
    private val getManga: GetManga,
    private val updateManga: UpdateManga,
    private val addTracks: AddTracks,
    getIncognitoState: GetIncognitoState,
    // KMK -->
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    private val toggleIncognito: ToggleIncognito,
    private val extensionManager: ExtensionManager,
    // KMK <--

    // SY -->
    exhPreferences: ExhPreferences,
    private val uiPreferences: UiPreferences,
    private val deleteSavedSearchById: DeleteSavedSearchById,
    private val insertSavedSearch: InsertSavedSearch,
    private val getSavedSearchById: GetSavedSearchById,
    private val updateSavedSearch: UpdateSavedSearch,
    private val upsertSavedSearch: UpsertSavedSearch,
    private val countFeedSavedSearchBySourceId: CountFeedSavedSearchBySourceId,
    private val insertFeedSavedSearch: InsertFeedSavedSearch,
    private val reorderSavedSearch: ReorderSavedSearch,
    private val getExhSavedSearch: GetExhSavedSearch,
    // SY <--
    // KUN -->
    private val titleFilterPreferences: TitleFilterPreferences,
    // KUN <--
    // KNS -->
    @Assisted restoredPlace: BrowsePlace? = null,
    // KNS <--
) : ViewModel() {

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(
            sourceId: Long,
            listingQuery: String?,
            filtersJson: String?,
            savedSearch: Long?,
            // KUN -->
            titleDerived: Boolean,
            // KUN <--
            // KNS -->
            restoredPlace: BrowsePlace?,
            // KNS <--
        ): BrowseSourceViewModel
    }

    val state: StateFlow<BrowseSourceViewModel.State>
        field = MutableStateFlow<BrowseSourceViewModel.State>(
            State(Listing.valueOf(listingQuery)),
        )

    // KUN -->
    /** Updates [state] from subclasses, which cannot access the backing field directly. */
    protected fun updateState(transform: (State) -> State) {
        state.update(transform)
    }
    // KUN <--

    var displayMode by sourcePreferences.sourceDisplayMode.asState(viewModelScope)

    val showContentRatingBadge by sourcePreferences.showContentRatingBadge.asState(viewModelScope)

    val source: Source? get() = state.value.source

    // SY -->
    val ehentaiBrowseDisplayMode by exhPreferences.enhancedEHentaiView.asState(viewModelScope)

    val startExpanded by uiPreferences.expandFilters.asState(viewModelScope)

    private val filterSerializer = FilterSerializer()

    private val _savedSearches = MutableStateFlow<List<EXHSavedSearch>>(emptyList())
    val savedSearches: StateFlow<List<EXHSavedSearch>> = _savedSearches

    init {
        viewModelScope.launch {
            state.map { it.source }
                .filterNotNull()
                .distinctUntilChanged()
                .flatMapLatest { source -> getExhSavedSearch.subscribe(source.id, /* KMK --> */ source::getFilterListOrEmpty /* KMK <-- */) }
                .collect { searches -> _savedSearches.value = searches }
        }
    }
    // SY <--

    // KMK -->
    var incognitoMode = mutableStateOf(false)
    // KMK <--

    // KNS -->
    /** The entries loaded for the current listing, and those left to resume it from after a background kill. */
    @Volatile
    private var loadedPages: LoadedPages? = null

    @Volatile
    private var pagesToResume: LoadedPages? = null

    /** What to come back to if Android closes the app while this source is open or behind another screen. */
    fun currentPlace(): BrowsePlace? {
        val state = state.value
        if (state.source == null) return null
        val listingFilters = (state.listing as? Listing.Search)?.filters?.toJson()
        return BrowsePlace(
            listingQuery = state.listing.query,
            savedSearchId = (state.listing as? Listing.Search)?.savedSearchId,
            toolbarQuery = state.toolbarQuery,
            listingFilters = listingFilters,
            sheetFilters = state.filters.toJson().takeIf { it != listingFilters },
            pages = (pagesToResume ?: loadedPages)?.takeIf { it.mangaIds.size <= MAX_SAVED_ENTRIES },
        )
    }

    private fun FilterList.toJson(): String? = runCatching { filterSerializer.serialize(this).toString() }.getOrNull()

    private fun Source.filtersFrom(json: String?): FilterList = getFilterListOrEmpty().also { filters ->
        if (json == null) return@also
        runCatching { filterSerializer.deserialize(filters, Json.decodeFromString<JsonArray>(json)) }
            .onFailure { logcat(LogPriority.WARN, it) { "Can't bring back the filters of $name" } }
    }

    private fun restore(source: Source, place: BrowsePlace) {
        pagesToResume = place.pages
        val listing = when (val listing = Listing.valueOf(place.listingQuery)) {
            is Listing.Search -> listing.copy(
                filters = source.filtersFrom(place.listingFilters),
                savedSearchId = place.savedSearchId,
            )
            else -> listing
        }
        state.update {
            it.copy(
                source = source,
                listing = listing,
                filters = source.filtersFrom(place.sheetFilters ?: place.listingFilters),
                toolbarQuery = place.toolbarQuery,
            )
        }
    }
    // KNS <--

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val source = sourceManager.getOrStub(sourceId)

            // KNS --> The place already holds what the query, filters and saved search below lead to
            if (restoredPlace != null) {
                restore(source, restoredPlace)
                return@launch
            }
            // KNS <--

            state.update {
                var query: String? = null
                var listing = it.listing

                if (listing is Listing.Search) {
                    // KUN -->
                    query = TitleFilterSearch.filterSourceQuery(
                        query = listing.query,
                        sourceId = source.id,
                        titleDerived = titleDerived,
                        preferences = titleFilterPreferences,
                    ) ?: listing.query
                    // KUN <--
                    listing = Listing.Search(query, /* KMK --> */ source.getFilterListOrEmpty() /* KMK <-- */)
                }

                it.copy(
                    source = source,
                    listing = listing,
                    filters = /* KMK --> */ source.getFilterListOrEmpty() /* KMK <-- */,
                    toolbarQuery = query,
                )
            }

            // SY -->
            val savedSearchId = savedSearch
            val jsonFilters = filtersJson
            val filters = state.value.filters
            if (savedSearchId != null) {
                val savedSearch = getExhSavedSearch.awaitOne(savedSearchId) { filters }
                if (savedSearch != null) {
                    search(
                        query = savedSearch.query,
                        filters = savedSearch.filterList,
                        // KMK -->
                        savedSearchId = savedSearchId,
                        // KMK <--
                    )
                }
            } else if (jsonFilters != null) {
                runCatching {
                    val filtersJson = Json.decodeFromString<JsonArray>(jsonFilters)
                    filterSerializer.deserialize(filters, filtersJson)
                    // KUN -->
                    search(filters = filters)
                    // KUN <--
                }
            }

            // SY <--
        }

        // KMK-->
        getIncognitoState.subscribe(sourceId)
            .onEach {
                if (!it) sourcePreferences.lastUsedSource.set(sourceId)
                incognitoMode.value = it
            }
            .launchIn(viewModelScope)
        // KMK <--
    }

    // KMK -->
    fun toggleIncognitoMode() {
        viewModelScope.launchIO {
            val packageName = when {
                source is StubSource -> null
                source?.isLocal() == true -> LOCAL_SOURCE_PACKAGE
                source?.isEhBasedSource() == true -> EH_PACKAGE
                else -> extensionManager.getExtensionPackage(sourceId)
            }
            packageName?.let {
                toggleIncognito.await(it, !incognitoMode.value)
            }
        }
    }
    // KMK <--

    /**
     * Flow of Pager flow tied to [State.listing]
     */
    private val hideInLibraryItems = sourcePreferences.hideInLibraryItems.get()
    val mangaPagerFlowFlow = state.map { it.source to it.listing }
        .filter { (source, _) -> source != null }
        .distinctUntilChanged()
        .map { (source, listing) -> source!! to listing }
        .map { (source, listing) ->
            // KNS -->
            loadedPages = null
            // KNS <--
            Pager(PagingConfig(pageSize = 25)) {
                // KNS -->
                ResumablePagingSource(
                    // KNS <--
                    // SY -->
                    delegate = createSourcePagingSource(source, listing.query ?: "", listing.filters),
                    // SY <--
                    // KNS -->
                    resumeFrom = pagesToResume,
                    getManga = getManga::await,
                    onLoaded = {
                        pagesToResume = null
                        loadedPages = it
                    },
                )
                // KNS <--
            }.flow.map { pagingData ->
                pagingData
                    // KUN -->
                    // Hide-in-library filters the resolved membership row (not the paging row or a
                    // StateFlow's initial snapshot), so a Hitomi favourite filed under another
                    // language source is hidden too.
                    .filter { (manga, _) ->
                        !hideInLibraryItems ||
                            !(getManga.awaitForMembership(manga.url, manga.source) ?: manga).favorite
                    }
                    // KUN <--
                    .map { (manga, metadata) ->
                        // KUN -->
                        // A Hitomi-family listing matches the user's favorite across the whole family,
                        // so the card (and its click/remove/add actions) carries the favorite row.
                        getManga.subscribeForMembership(manga.url, manga.source)
                            // KUN <--
                            .map { it ?: manga }
                            // SY -->
                            .combineMetadata(metadata)
                            // SY <--
                            // KUN -->
                            // Ported from Mihon 2d1d2e4cab ("Rework database queries for the new schema"):
                            // query an entry only while it is shown. The initial value is the paging row
                            // as a Pair, because combineMetadata maps the flow to Pair<Manga, RaisedSearchMetadata?>.
                            .stateIn(
                                viewModelScope,
                                SharingStarted.WhileSubscribed(5.seconds),
                                manga to metadata,
                            )
                        // KUN <--
                    }
            }
                .cachedIn(viewModelScope)
        }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyFlow())

    fun getColumnsPreference(orientation: Int): GridCells {
        val isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE
        val columns = if (isLandscape) {
            libraryPreferences.landscapeColumns
        } else {
            libraryPreferences.portraitColumns
        }.get()
        return if (columns == 0) GridCells.Adaptive(128.dp) else GridCells.Fixed(columns)
    }

    // SY -->
    open fun Flow<Manga>.combineMetadata(metadata: RaisedSearchMetadata?): Flow<Pair<Manga, RaisedSearchMetadata?>> {
        val metadataSource = source?.getMainSource<MetadataSource<*, *>>()
        return map { manga ->
            manga to (metadataSource?.let { manga.memo.syMetadata()?.raiseMetadata(it.metaClass) ?: metadata })
        }
    }
    // SY <--

    fun resetFilters() {
        // KMK -->
        setFilters(source?.getFilterListOrEmpty() ?: FilterList())
        // KMK <--
    }

    fun setListing(listing: Listing) {
        state.update { it.copy(listing = listing, toolbarQuery = null) }
    }

    fun setFilters(filters: FilterList) {
        state.update {
            it.copy(
                filters = filters,
            )
        }
    }

    fun search(
        query: String? = null,
        filters: FilterList? = null,
        // KMK -->
        savedSearchId: Long? = null,
        // KMK <--
    ) {
        // SY -->
        if (filters != null && filters !== state.value.filters) {
            // KMK -->
            setFilters(filters)
            // KMK <--
        }
        // SY <--
        val input = state.value.listing as? Listing.Search
            ?: Listing.Search(query = null, filters = /* KMK --> */ source?.getFilterListOrEmpty() /* KMK <-- */ ?: FilterList())

        // KUN -->
        val rawQuery = query ?: input.query
        // KUN <--
        state.update {
            it.copy(
                listing = input.copy(
                    // KUN -->
                    query = rawQuery,
                    // KUN <--
                    filters = filters ?: input.filters,
                    // KMK -->
                    savedSearchId = savedSearchId,
                    // KMK <--
                ),
                // KUN -->
                toolbarQuery = rawQuery,
                // KUN <--
            )
        }
    }

    fun searchGenre(genreName: String) {
        val defaultFilters = /* KMK --> */ source?.getFilterListOrEmpty() /* KMK <-- */ ?: return
        var genreExists = false

        filter@ for (sourceFilter in defaultFilters) {
            if (sourceFilter is SourceModelFilter.Group<*>) {
                for (filter in sourceFilter.state) {
                    if (filter is SourceModelFilter<*> && filter.name.equals(genreName, true)) {
                        when (filter) {
                            is SourceModelFilter.TriState -> filter.state = 1
                            is SourceModelFilter.CheckBox -> filter.state = true
                            else -> {}
                        }
                        genreExists = true
                        break@filter
                    }
                }
            } else if (sourceFilter is SourceModelFilter.Select<*>) {
                val index = sourceFilter.values.filterIsInstance<String>()
                    .indexOfFirst { it.equals(genreName, true) }

                if (index != -1) {
                    sourceFilter.state = index
                    genreExists = true
                    break
                }
            }
        }

        state.update {
            val listing = if (genreExists) {
                Listing.Search(query = null, filters = defaultFilters)
            } else {
                Listing.Search(query = genreName, filters = defaultFilters)
            }
            it.copy(
                filters = defaultFilters,
                listing = listing,
                toolbarQuery = listing.query,
            )
        }
    }

    /**
     * Adds or removes a manga from the library.
     *
     * @param manga the manga to update.
     */
    fun changeMangaFavorite(manga: Manga) {
        appScope.launch {
            val source = source ?: return@launch
            val favorite = !manga.favorite
            val update = if (manga.favorite) {
                manga.removeCovers(coverCache)
                MangaUpdate(manga.id) {
                    this.favorite = false
                    dateAdded = null
                }
            } else {
                setMangaDefaultChapterFlags.await(manga)
                addTracks.bindEnhancedTrackers(manga, sourceManager.getOrStub(manga.source))
                MangaUpdate(manga.id) {
                    this.favorite = true
                    dateAdded = Clock.System.now()
                }
            }

            updateManga.await(update)
            // KMK -->
            val fetchMetadataOnAdd = libraryPreferences.fetchMetadataOnAdd.get()
            val fetchChaptersOnAdd = libraryPreferences.fetchChaptersOnAdd.get()
            if (favorite && (fetchMetadataOnAdd || fetchChaptersOnAdd)) {
                try {
                    // Use `manga` instead of `new` so its title got updated with source's `getMangaDetails`
                    updateMangaFromRemote(
                        source = source,
                        manga = manga,
                        // KUN --> upstream 27cee4dfc3 renamed these flags
                        updateDetails = fetchMetadataOnAdd,
                        updateChapters = fetchChaptersOnAdd,
                        // KUN <--
                    )
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e)
                }
            }
            // KMK <--
        }
    }

    fun addFavorite(manga: Manga) {
        viewModelScope.launch {
            val categories = getCategories()
            val defaultCategoryId = libraryPreferences.defaultCategory.get()
            val defaultCategory = categories.find { it.id == defaultCategoryId.toLong() }

            when {
                // Default category set
                defaultCategory != null -> {
                    moveMangaToCategories(manga, defaultCategory)

                    changeMangaFavorite(manga)
                }

                // Automatic 'Default' or no categories
                defaultCategoryId == 0 || categories.isEmpty() -> {
                    moveMangaToCategories(manga)

                    changeMangaFavorite(manga)
                }

                // Choose a category
                else -> {
                    val preselectedIds = getCategories.await(manga.id).map { it.id }
                    setDialog(
                        Dialog.ChangeMangaCategory(
                            manga,
                            categories.mapAsCheckboxState { it.id in preselectedIds }.toList(),
                        ),
                    )
                }
            }
        }
    }

    // SY -->
    open fun createSourcePagingSource(source: Source, query: String, filters: FilterList): SourcePagingSource {
        return getRemoteManga(sourceId, query, filters)
    }
    // SY <--

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(): List<Category> {
        return getCategories.subscribe()
            .firstOrNull()
            ?.filterNot { it.isSystemCategory }
            .orEmpty()
    }

    // KNS -->
    private var duplicateCheckJob: Job? = null

    /**
     * Long press on a browse entry: removes it from the library if it is in it, otherwise loads its details from
     * the source if needed (a progress dialog is shown meanwhile), looks for duplicates in the library and either
     * opens the duplicates dialog or adds it.
     */
    fun addRemoveManga(manga: Manga) {
        duplicateCheckJob?.cancel()
        if (manga.favorite) {
            setDialog(Dialog.RemoveManga(manga))
            return
        }
        duplicateCheckJob = viewModelScope.launch(Dispatchers.IO) {
            setDialog(Dialog.CheckingDuplicates)
            val check = try {
                checkDuplicateLibraryManga(manga)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
                null
            }
            // KNS --> A failed or incomplete local check cannot prove that no duplicate exists.
            when {
                check == null -> setDialog(Dialog.DuplicateCheckFailed(manga))
                check.duplicates.isNotEmpty() ->
                    setDialog(Dialog.AddDuplicateManga(check.manga, check.duplicates, check.chapterCount))
                check.canAddWithoutConfirmation() -> {
                    setDialog(null)
                    addFavorite(manga)
                }
                else -> setDialog(Dialog.DuplicateCheckFailed(manga))
            }
            // KNS <--
        }
    }

    fun cancelDuplicateCheck() {
        duplicateCheckJob?.cancel()
        setDialog(null)
    }
    // KNS <--
    // KUN -->
    fun removeDuplicateFromLibrary(manga: Manga) {
        val dialog = state.value.dialog as? Dialog.AddDuplicateManga ?: return
        appScope.launch {
            val result = DuplicateEntryFixes.removeDuplicate(
                duplicates = dialog.duplicates,
                target = dialog.manga,
                candidate = manga,
                unfavorite = { candidate ->
                    if (updateManga.awaitUpdateFavorite(candidate.id, false)) {
                        candidate.removeCovers(coverCache)
                        true
                    } else {
                        false
                    }
                },
            )
            if (!result.removed) return@launch
            val current = state.value.dialog as? Dialog.AddDuplicateManga ?: return@launch
            if (current.manga.id != dialog.manga.id) return@launch
            val remaining = DuplicateEntryFixes.withoutDuplicate(current.duplicates, current.manga, manga)
            when (DuplicateEntryFixes.continuation(remaining, bulk = false)) {
                DuplicateRemovalContinuation.Stay -> setDialog(current.copy(duplicates = remaining))
                DuplicateRemovalContinuation.Dismiss -> setDialog(null)
                is DuplicateRemovalContinuation.ContinueBulk -> setDialog(null)
            }
        }
    }
    // KUN <--

    private fun moveMangaToCategories(manga: Manga, vararg categories: Category) {
        moveMangaToCategories(manga, categories.filter { it.id != 0L }.map { it.id })
    }

    fun moveMangaToCategories(manga: Manga, categoryIds: List<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            setMangaCategories.await(
                mangaId = manga.id,
                categoryIds = categoryIds.toList(),
            )
        }
    }

    fun openFilterSheet() {
        setDialog(Dialog.Filter)
    }

    fun setDialog(dialog: Dialog?) {
        state.update { it.copy(dialog = dialog) }
    }

    fun showMigrateDialog(currentMangaId: Long, target: Manga) {
        viewModelScope.launch {
            val current = getManga.await(currentMangaId) ?: return@launch
            setDialog(Dialog.Migrate(target = target, current = current))
        }
    }

    fun setToolbarQuery(query: String?) {
        state.update { it.copy(toolbarQuery = query) }
    }

    // KNS -->
    private companion object {
        const val MAX_SAVED_ENTRIES = 5000
    }
    // KNS <--

    sealed class Listing(open val query: String?, open val filters: FilterList) {
        data object Popular : Listing(query = GetRemoteManga.QUERY_POPULAR, filters = FilterList())
        data object Latest : Listing(query = GetRemoteManga.QUERY_LATEST, filters = FilterList())
        data class Search(
            override val query: String?,
            override val filters: FilterList,
            // KMK -->
            val savedSearchId: Long? = null,
            // KMK <--
        ) : Listing(query = query, filters = filters)

        companion object {
            fun valueOf(query: String?): Listing {
                return when (query) {
                    GetRemoteManga.QUERY_POPULAR -> Popular
                    GetRemoteManga.QUERY_LATEST -> Latest
                    else -> Search(query = query, filters = FilterList()) // filters are filled in later
                }
            }
        }
    }

    sealed interface Dialog {
        data object Filter : Dialog
        data class RemoveManga(val manga: Manga) : Dialog
        data object CheckingDuplicates : Dialog
        // KNS -->
        data class DuplicateCheckFailed(val manga: Manga) : Dialog
        // KNS <--

        data class AddDuplicateManga(
            val manga: Manga,
            val duplicates: List<MangaWithChapterCount>,
            // KNS -->
            val incomingChapterCount: Long? = null,
            // KNS <--
        ) : Dialog
        data class ChangeMangaCategory(
            val manga: Manga,
            val initialSelection: List<CheckboxState.State<Category>>,
        ) : Dialog
        data class Migrate(val target: Manga, val current: Manga) : Dialog

        // SY -->
        data class DeleteSavedSearch(val idToDelete: Long, val name: String) : Dialog
        data class CreateSavedSearch(val currentSavedSearches: List<String>) : Dialog
        data class RenameSavedSearch(val id: Long, val name: String) : Dialog
        data class UpdateSavedSearch(val name: String) : Dialog
        data class AddFeed(val feedId: Long, val name: String) : Dialog
        // SY <--
    }

    @Immutable
    data class State(
        val listing: Listing,
        val source: Source? = null,
        val filters: FilterList = FilterList(),
        val toolbarQuery: String? = null,
        val dialog: Dialog? = null,
        // SY -->
        val filterable: Boolean = true,
        // SY <--
    ) {
        val isUserQuery get() = listing is Listing.Search && !listing.query.isNullOrEmpty()
    }

    // EXH -->
    /** Show a dialog to enter name for new saved search */
    fun onSaveSearch() {
        viewModelScope.launchIO {
            val names = savedSearches.value.map { it.name }.toList()
            state.update { it.copy(dialog = Dialog.CreateSavedSearch(names)) }
        }
    }

    /** Open a saved search */
    fun onSavedSearch(
        // KMK -->
        loadedSearch: EXHSavedSearch,
        // KMK <--
        onToast: (StringResource) -> Unit,
    ) {
        // KMK -->
        resetFilters()
        // KMK <--
        viewModelScope.launchIO {
            // KMK -->
            // KUN -->
            val source = source ?: return@launchIO
            // KUN <--
            val search = getExhSavedSearch.awaitOne(loadedSearch.id, source::getFilterListOrEmpty) ?: loadedSearch
            // KMK <--

            if (search.filterList == null && state.value.filters.isNotEmpty()) {
                withUIContext {
                    onToast(SYMR.strings.save_search_invalid)
                }
                return@launchIO
            }

            val allDefault = search.filterList != null &&
                search.filterList == /* KMK --> */ source.getFilterListOrEmpty() /* KMK <-- */
            setDialog(null)

            val filters = search.filterList
                ?.takeUnless { allDefault }
                ?: /* KMK --> */ source.getFilterListOrEmpty() /* KMK <-- */

            state.update {
                it.copy(
                    listing = Listing.Search(
                        query = search.query,
                        filters = filters,
                        // KMK -->
                        savedSearchId = search.id,
                        // KMK <--
                    ),
                    filters = filters,
                    toolbarQuery = search.query,
                )
            }
        }
    }

    fun onSavedSearchRename(search: EXHSavedSearch) {
        state.update { it.copy(dialog = Dialog.RenameSavedSearch(search.id, search.name)) }
    }

    fun onSavedSearchUpdate(search: EXHSavedSearch) {
        state.update { it.copy(dialog = Dialog.UpdateSavedSearch(search.name)) }
    }

    fun updateSearch(name: String, onToast: (StringResource) -> Unit) {
        appScope.launch {
            // KUN -->
            val source = source ?: return@launch
            // KUN <--
            val query = state.value.toolbarQuery?.takeUnless {
                it.isBlank() || it == GetRemoteManga.QUERY_POPULAR || it == GetRemoteManga.QUERY_LATEST
            }?.trim()
            val filterList = state.value.filters.ifEmpty {
                /* KMK --> */ source.getFilterListOrEmpty() /* KMK <-- */
            }
            val filtersJson = try {
                SavedSearchFilters.serialize(filterList)
            } catch (_: Exception) {
                withUIContext {
                    onToast(SYMR.strings.save_search_invalid)
                }
                return@launch
            }
            upsertSavedSearch.await(
                source = source.id,
                name = name,
                query = query,
                filtersJson = filtersJson,
            )
        }
    }

    /** Show dialog to delete saved search */
    fun onSavedSearchDelete(search: EXHSavedSearch) {
        state.update { it.copy(dialog = Dialog.DeleteSavedSearch(search.id, search.name)) }
    }

    fun renameSearch(id: Long, name: String, onToast: (StringResource) -> Unit) {
        appScope.launch {
            val search = getSavedSearchById.awaitOrNull(id) ?: return@launch
            try {
                updateSavedSearch.await(id, name, search.query, search.filtersJson)
            } catch (_: Exception) {
                withUIContext {
                    onToast(SYMR.strings.save_search_invalid_name)
                }
            }
        }
    }

    private suspend fun hasTooManyFeeds(): Boolean {
        return countFeedSavedSearchBySourceId.await(sourceId) > 10
    }

    fun onSavedSearchAddToFeed(
        search: EXHSavedSearch,
        onToast: (StringResource) -> Unit,
    ) {
        appScope.launch {
            if (hasTooManyFeeds()) {
                withUIContext {
                    onToast(KMR.strings.too_many_in_feed)
                }
                return@launch
            }
            openAddFeed(search.id, search.name)
        }
    }

    fun openAddFeed(feedId: Long, name: String) {
        state.update { it.copy(dialog = Dialog.AddFeed(feedId, name)) }
    }

    fun createFeed(savedSearchId: Long) {
        appScope.launch {
            insertFeedSavedSearch.await(
                FeedSavedSearch(
                    id = -1,
                    source = sourceId,
                    savedSearch = savedSearchId,
                    global = false,
                    feedOrder = 0,
                ),
            )
        }
    }

    /** Save a search */
    fun saveSearch(
        name: String,
        onToast: (StringResource) -> Unit,
    ) {
        viewModelScope.launchNonCancellable {
            val source = source ?: return@launchNonCancellable
            val query = state.value.toolbarQuery?.takeUnless {
                it.isBlank() || it == GetRemoteManga.QUERY_POPULAR || it == GetRemoteManga.QUERY_LATEST
            }?.trim()
            val filterList = state.value.filters.ifEmpty {
                /* KMK --> */ source.getFilterListOrEmpty() /* KMK <-- */
            }
            val filtersJson = try {
                SavedSearchFilters.serialize(filterList)
            } catch (_: Exception) {
                withUIContext {
                    onToast(SYMR.strings.save_search_invalid)
                }
                return@launchNonCancellable
            }
            // KNS -->
            // Saving under a name that is already taken replaces that search in place (as on the previous personal
            // fork), so its position and the feeds that point at it stay. The match ignores case, the stored
            // name stays as it was.
            val existing = savedSearches.value.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
            if (existing != null) {
                updateSavedSearch.await(existing.id, existing.name, query, filtersJson)
            } else {
                insertSavedSearch.await(
                    source = source.id,
                    name = name.trim(),
                    query = query,
                    filtersJson = filtersJson,
                )
            }
            // KNS <--
        }
    }

    fun deleteSearch(savedSearchId: Long) {
        viewModelScope.launchNonCancellable {
            deleteSavedSearchById.await(savedSearchId)
        }
    }

    fun onSavedSearchReorder(orderedIds: List<Long>) {
        appScope.launch {
            reorderSavedSearch.changeOrder(sourceId, orderedIds)
            val byId = savedSearches.value.associateBy { it.id }
            _savedSearches.value = orderedIds.mapNotNull { byId[it] }
        }
    }

    fun onMangaDexRandom(onRandomFound: (String) -> Unit) {
        viewModelScope.launchIO {
            val source = source ?: return@launchIO
            // KMK -->
            // Nothing caught a failure here (offline, an error from MangaDex, an Error from the extension), which
            // crashed the app
            val random = try {
                source.getMainSource<MangaDex>()?.fetchRandomMangaUrl()
            } catch (e: Throwable) {
                // Rethrows only this coroutine's own cancellation: a CancellationException from the extension (its
                // own timeout) is a failure like any other
                ensureActive()
                this@BrowseSourceViewModel.xLogE("Failed to get a random title from ${source.name}", e)
                val context = Injekt.get<Application>()
                withUIContext { context.toast(with(context) { e.formattedMessage }) }
                null
            } ?: return@launchIO
            // KMK <--
            onRandomFound(random)
        }
    }
    // EXH <--
}

// KNS --> Only a completed, duplicate-free check may add a manga without confirmation.
internal fun DuplicateCheck?.canAddWithoutConfirmation(): Boolean =
    this?.complete == true && duplicates.isEmpty()
// KNS <--
