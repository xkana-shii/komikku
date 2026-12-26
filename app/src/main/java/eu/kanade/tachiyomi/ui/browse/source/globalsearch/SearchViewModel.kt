package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.produceState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import exh.log.xLogE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.preference.toggle
import tachiyomi.core.common.util.QuerySanitizer.sanitize
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.SourceCategory
import tachiyomi.domain.source.model.legacyLang
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

abstract class SearchViewModel(
    initialState: State = State(),
    sourcePreferences: SourcePreferences,
    private val sourceManager: SourceManager,
    private val extensionManager: ExtensionManager,
    private val networkToLocalManga: NetworkToLocalManga,
    // KUN -->
    protected val getManga: GetManga,
    // KUN <--
    private val preferences: SourcePreferences,
    // SY -->
    private val sourceCategoryRepository: SourceCategoryRepository,
    // SY <--
) : ViewModel() {

    val state: StateFlow<State>
        field = MutableStateFlow<State>(
            initialState.copy(showContentRatingBadge = sourcePreferences.showContentRatingBadge.get()),
        )

    // Subclasses can't touch the backing field (Kotlin forbids a visibility modifier on one),
    // so state writes from them go through here.
    protected fun updateState(function: (State) -> State) {
        state.update(function)
    }

    private val coroutineDispatcher = Dispatchers.IO.limitedParallelism(5)
    private var searchJob: Job? = null

    // KMK -->
    // Numbers the searches, so a batch from one that a newer search replaced is never written into its items
    private var lastSearchId = 0
    // KMK <--

    private val enabledLanguages = sourcePreferences.enabledLanguages.get()
    private val disabledSources = sourcePreferences.disabledSources.get()
    protected val pinnedSources = sourcePreferences.pinnedSources.get()

    // KNS --> the Sources tab's `sourceId|category` entries, for the Global Search category scope
    protected val sourcesInCategories = sourcePreferences.sourcesTabSourcesInCategories.get()
    // KNS <--
    // KMK -->
    // Sort keys are built once per source: building them on every comparison of every sort pinned
    // the CPU when hundreds of sources returned results
    private val pinnedSourceIds = pinnedSources.mapNotNullTo(HashSet()) { it.toLongOrNull() }
    // Parsed once too: getEnabledSources() runs on the main thread each time the search screen recomposes
    private val disabledSourceIds = disabledSources.mapNotNullTo(HashSet()) { it.toLongOrNull() }
    // Keyed by instance, not ID, so a source replaced by an extension update gets its new name
    private val sourceSortNames = ConcurrentHashMap<Source, String>()

    protected val Source.isPinned: Boolean
        get() = id in pinnedSourceIds

    private val Source.sortName: String
        get() = sourceSortNames.getOrPut(this) { "${name.lowercase()} ($legacyLang)" }
    // KMK <--

    private var lastQuery: String? = null
    private var lastSourceFilter: SourceFilter? = null

    // SY -->
    private var lastCategoryFilter: Long? = null
    // SY <--

    protected var extensionFilter: String? = null

    // KNS -->
    /** Results from before a background kill, used by the first search for the same query instead of searching again. */
    @Volatile
    protected var placeToResume: SearchPlace? = null

    fun currentPlace(): SearchPlace? {
        placeToResume?.let { return it }
        val query = lastQuery ?: return null
        val state = state.value
        var saved = 0
        return SearchPlace(
            query = query,
            typedQuery = state.searchQuery.takeIf { it != query },
            categoryId = state.categoryFilter,
            sources = state.items.map { (source, result) ->
                val mangaIds = (result as? SearchItemResult.Success)?.result?.map { it.id }
                saved += mangaIds?.size ?: 0
                if (mangaIds == null || saved > MAX_SAVED_ENTRIES) {
                    SearchPlace.SourceResults(source.id)
                } else {
                    SearchPlace.SourceResults(source.id, loaded = true, mangaIds = mangaIds)
                }
            },
        )
    }

    private suspend fun SearchPlace.resume(): Map<Source, SearchItemResult> {
        val sources = sourceManager.getVisibleSources().associateBy { it.id }
        return this.sources.mapNotNull { saved ->
            val source = sources[saved.sourceId] ?: return@mapNotNull null
            val mangas = saved.mangaIds.mapNotNull { getManga.await(it) }
            val isComplete = saved.loaded && (mangas.isNotEmpty() || saved.mangaIds.isEmpty())
            source to if (isComplete) SearchItemResult.Success(mangas) else SearchItemResult.Loading
        }.toMap()
    }
    // KNS <--

    open val sortComparator = { map: Map<Source, SearchItemResult> ->
        compareBy<Source>(
            { (map[it] as? SearchItemResult.Success)?.isEmpty ?: true },
            { !it.isPinned },
            { it.sortName },
            // KNS -->
            // toSortedMap() drops keys that compare equal, so sources sharing a name and language need a unique
            // tie-breaker (Komikku 07f6b434e8)
            { it.id },
            // KNS <--
        )
    }

    init {
        viewModelScope.launch {
            preferences.globalSearchFilterState.changes().collectLatest { filterState ->
                state.update { it.copy(onlyShowHasResults = filterState) }
            }
        }
        // KMK -->
        viewModelScope.launch {
            preferences.globalSearchPinnedState.changes().collectLatest { pinnedState ->
                state.update { it.copy(sourceFilter = pinnedState) }
            }
        }
        // KMK <--
        // SY -->
        viewModelScope.launch {
            sourceCategoryRepository.getCategoriesAsFlow().collectLatest { categories ->
                state.update { it.copy(categories = categories) }
            }
        }
        // SY <--
    }

    // KUN -->
    /**
     * The manga subscription for a result row. Global search resolves the user's favorite across
     * the Hitomi source family; migration search overrides this to keep the exact source row.
     */
    protected open fun subscribeManga(initialManga: Manga): Flow<Manga?> =
        getManga.subscribeForMembership(initialManga.url, initialManga.source)

    /**
     * Membership stream used by [getManga]: the selected source row, falling back to the current
     * listing row instead of retaining a stale favorite row when it disappears.
     */
    internal fun membershipFlow(initialManga: Manga): Flow<Manga> =
        subscribeManga(initialManga).map { it ?: initialManga }

    @Composable
    fun getManga(initialManga: Manga): androidx.compose.runtime.State<Manga> {
        return produceState(initialValue = initialManga) {
            membershipFlow(initialManga).collectLatest { value = it }
        }
    }
    // KUN <--

    open suspend fun getEnabledSources(): List<Source> {
        return sourceManager.getVisibleSources()
            // KMK -->
            .filter { (it.legacyLang in enabledLanguages || it.isLocal()) && it.id !in disabledSourceIds }
            // KMK <--
            .sortedWith(
                compareBy(
                    // KMK -->
                    // Runs on the main thread each time the search screen recomposes, through hasPinnedSources()
                    { !it.isPinned },
                    { it.sortName },
                    // KMK <--
                ),
            )
    }

    // KMK -->
    suspend fun hasPinnedSources(): Boolean = getEnabledSources().any { it.isPinned }

    suspend fun shouldPinnedSourcesHidden() {
        if (!hasPinnedSources()) {
            preferences.globalSearchPinnedState.set(SourceFilter.All)
        }
    }
    // KMK <--

    private suspend fun getSelectedSources(): List<Source> {
        val enabledSources = getEnabledSources()

        val filter = extensionFilter
        if (filter.isNullOrEmpty()) {
            // SY -->
            val categoryId = state.value.categoryFilter
            if (categoryId == null) return enabledSources
            val assignedSourceIds = sourceCategoryRepository.getAssignments()
                .entries
                .filter { categoryId in it.value }
                .mapTo(mutableSetOf()) { it.key }
            return enabledSources.filter { it.id in assignedSourceIds }
            // SY <--
        }

        // SY -->
        val filteredSourceIds = extensionManager.getLoadedExtensions()
            .filter { it.pkgName == filter }
            .flatMap { it.sources }
            .map { it.id }
        return enabledSources.filter { it.id in filteredSourceIds }
        // SY <--
    }

    fun updateSearchQuery(query: String?) {
        state.update { it.copy(searchQuery = query) }
    }

    fun setSourceFilter(filter: SourceFilter) {
        preferences.globalSearchPinnedState.set(filter)
        search()
    }

    // SY -->
    fun setCategoryFilter(categoryId: Long?) {
        if (categoryId != null) {
            // an active extension filter would take precedence and ignore the category filter
            extensionFilter = null
        }
        state.update {
            it.copy(
                categoryFilter = categoryId,
                // a category filter narrows the sources
                sourceFilter = if (categoryId != null) SourceFilter.All else it.sourceFilter,
            )
        }
        search()
    }
    // SY <--

    fun toggleFilterResults() {
        preferences.globalSearchFilterState.toggle()
    }

    fun search() {
        val query = state.value.searchQuery
        val sourceFilter = state.value.sourceFilter
        // SY -->
        val categoryFilter = state.value.categoryFilter
        // SY <--

        if (query.isNullOrBlank()) return

        val sameQuery = this.lastQuery == query
        // SY -->
        if (sameQuery && this.lastSourceFilter == sourceFilter && this.lastCategoryFilter == categoryFilter) return
        // SY <--

        this.lastQuery = query
        this.lastSourceFilter = sourceFilter
        // SY -->
        this.lastCategoryFilter = categoryFilter
        // SY <--

        searchJob?.cancel()
        // KMK -->
        val searchId = ++lastSearchId
        // KMK <--

        searchJob = viewModelScope.launch(Dispatchers.IO) {
            // KMK -->
            // Sources hand their results to a single collector, which adds them to the state in batches
            val results = Channel<Pair<Source, SearchItemResult>>(Channel.UNLIMITED)
            launch { collectResults(results, searchId) }
            // KMK <--
            // KNS --> The sources of the search being resumed, whatever the filters say by now
            val resumed = placeToResume?.takeIf { it.query == query }?.resume().orEmpty()
            val sources = if (resumed.isNotEmpty()) resumed.keys.toList() else getSelectedSources()
            // KNS <--

            // Reuse previous results if possible
            // KNS -->
            if (resumed.isNotEmpty()) {
                updateItems(resumed, searchId)
                // KNS <--
            } else if (sameQuery) {
                val existingResults = state.value.items
                updateItems(
                    sources
                        .associateWith { existingResults[it] ?: SearchItemResult.Loading }
                        .toMap(),
                    // KMK -->
                    searchId,
                    // KMK <--
                )
            } else {
                updateItems(
                    sources
                        .associateWith { SearchItemResult.Loading }
                        .toMap(),
                    // KMK -->
                    searchId,
                    // KMK <--
                )
            }

            // KNS -->
            ensureActive()
            placeToResume = null
            // KNS <--

            sources.map { source ->
                async {
                    if (state.value.items[source] !is SearchItemResult.Loading) {
                        return@async
                    }

                    try {
                        val page = withContext(coroutineDispatcher) {
                            source.getSearchManga(1, query.sanitize(), source.getFilterList())
                        }

                        val titles = page.mangas
                            .map { it.toDomainManga(source) }
                            .distinctBy { it.url }
                            .let { networkToLocalManga(it) }

                        if (isActive) {
                            // KMK -->
                            results.send(source to SearchItemResult.Success(titles))
                            // KMK <--
                        }
                        // KMK -->
                        // Throwable, not Exception: an Error from an extension (TODO(), a class missing from the app)
                        // would fail the whole search and crash the app. A cancelled search sends nothing, as before.
                    } catch (e: Throwable) {
                        // Unlike a failed request, an Error is a bug in the extension or a mismatch with the app.
                        // Only its message is shown, so log its stack trace, which the crash it used to cause kept.
                        if (e is Error) {
                            this@SearchViewModel.xLogE(
                                "Search failed in ${source.name} (${source.lang}, ${source.id})",
                                e,
                            )
                        }
                        // KMK <--
                        if (isActive) {
                            // KMK -->
                            results.send(source to SearchItemResult.Error(e))
                            // KMK <--
                        }
                    }
                }
            }
                .awaitAll()
            // KMK -->
            results.close()
            // KMK <--
        }
    }

    private fun updateItems(
        items: Map<Source, SearchItemResult>,
        // KMK -->
        searchId: Int,
        // KMK <--
    ) {
        state.update {
            it.copy(
                items = items
                    .toSortedMap(sortComparator(items))
                    .toMap(),
                // KMK -->
                searchId = searchId,
                // KMK <--
            )
        }
    }

    // KMK -->
    /**
     * Adds each search result from [results] to the state until the channel is closed. Results that
     * arrive together are sorted into the list at once, and the list changes at most once per
     * [RESULTS_BATCH_INTERVAL]. [searchId] is the search the results belong to.
     *
     * Adding and sorting each result in its own `mutableState.update` made hundreds of sources finishing
     * together retry the sort on every IO thread, pinning the CPU, and recomposed the list once per source.
     */
    private suspend fun collectResults(results: ReceiveChannel<Pair<Source, SearchItemResult>>, searchId: Int) {
        for ((source, result) in results) {
            val batch = mutableMapOf(source to result)
            while (true) {
                batch += results.tryReceive().getOrNull() ?: break
            }
            putItems(batch, searchId)
            delay(RESULTS_BATCH_INTERVAL)
        }
    }

    private fun putItems(results: Map<Source, SearchItemResult>, searchId: Int) {
        // Read the items inside update {} so a result is never lost to another update (mihonapp/mihon#4037).
        // The collector is the only writer of the items during a search, so the sort only runs again when
        // another part of the state (the query being typed, a filter) changes at the same moment.
        state.update { currentState ->
            // A batch from a search that a newer one replaced is dropped instead of being mixed into its results.
            // Checking the state's search ID inside update {} holds even when the new search wrote items equal to
            // the ones this batch read, which leaves the compare-and-set nothing to conflict with.
            if (currentState.searchId != searchId) return@update currentState
            // KUN --> Komikku's state is `state` and `items` is a Map; keys are matched by source ID
            val newResults = results.mapNotNull { (source, result) ->
                currentState.items.keys.find { it.id == source.id }?.let { it to result }
            }
            if (newResults.isEmpty()) return@update currentState
            val newItems = currentState.items + newResults
            // KUN <--
            currentState.copy(
                items = newItems
                    .toSortedMap(sortComparator(newItems))
                    .toMap(),
            )
        }
    }
    // KMK <--

    fun setMigrateDialog(currentId: Long, target: Manga) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = getManga.await(currentId) ?: return@launch
            state.update { it.copy(dialog = Dialog.Migrate(target, current)) }
        }
    }

    fun clearDialog() {
        state.update { it.copy(dialog = null) }
    }

    @Immutable
    data class State(
        val from: Manga? = null,
        val searchQuery: String? = null,
        val sourceFilter: SourceFilter = SourceFilter.PinnedOnly,
        val onlyShowHasResults: Boolean = false,
        val items: Map<Source, SearchItemResult> = mapOf(),
        val dialog: Dialog? = null,
        val showContentRatingBadge: Boolean = false,
        // SY -->
        val categoryFilter: Long? = null,
        val categories: List<SourceCategory> = emptyList(),
        // SY <--
        // KMK -->
        // The search the items belong to
        val searchId: Int = 0,
        // KMK <--
    ) {
        val progress: Int = items.count { it.value !is SearchItemResult.Loading }
        val total: Int = items.size
        val filteredItems = items.filter { (_, result) -> result.isVisible(onlyShowHasResults) }
            .toMap()
    }

    sealed interface Dialog {
        data class Migrate(val target: Manga, val current: Manga) : Dialog
    }

    // KMK -->
    internal companion object {
        val RESULTS_BATCH_INTERVAL = 200.milliseconds

        // KNS -->
        private const val MAX_SAVED_ENTRIES = 5000
        // KNS <--
    }
    // KMK <--
}

enum class SourceFilter {
    All,
    PinnedOnly,
}

sealed interface SearchItemResult {
    data object Loading : SearchItemResult

    data class Error(
        val throwable: Throwable,
    ) : SearchItemResult

    data class Success(
        val result: List<Manga>,
    ) : SearchItemResult {
        val isEmpty: Boolean
            get() = result.isEmpty()
    }

    fun isVisible(onlyShowHasResults: Boolean): Boolean {
        return !onlyShowHasResults || (this is Success && !this.isEmpty)
    }
}
