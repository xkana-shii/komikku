package eu.kanade.tachiyomi.ui.browse.source

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.core.preference.asState
import eu.kanade.domain.source.interactor.CreateSourceCategory
import eu.kanade.domain.source.interactor.GetEnabledSources
import eu.kanade.domain.source.interactor.GetShowLatest
import eu.kanade.domain.source.interactor.GetSourceCategories
import eu.kanade.domain.source.interactor.GetSourceCategoryAssignments
import eu.kanade.domain.source.interactor.SetSourceCategories
import eu.kanade.domain.source.interactor.ToggleExcludeFromDataSaver
import eu.kanade.domain.source.interactor.ToggleSource
import eu.kanade.domain.source.interactor.ToggleSourcePin
import eu.kanade.domain.source.model.installedExtension
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.source.service.SourcePreferences.DataSaver
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.browse.SourceUiModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.domain.extension.model.ContentWarning
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.model.SourceCategory
import kotlin.time.Duration.Companion.seconds

@AssistedInject
class SourcesViewModel(
    @Assisted val smartSearchConfig: SmartSearchConfig?,
    private val getEnabledSources: GetEnabledSources,
    private val toggleSource: ToggleSource,
    private val toggleSourcePin: ToggleSourcePin,
    // SY -->
    private val uiPreferences: UiPreferences,
    private val getSourceCategories: GetSourceCategories,
    private val getSourceCategoryAssignments: GetSourceCategoryAssignments,
    private val getShowLatest: GetShowLatest,
    private val toggleExcludeFromDataSaver: ToggleExcludeFromDataSaver,
    private val setSourceCategories: SetSourceCategories,
    private val createSourceCategory: CreateSourceCategory,
    private val sourcePreferences: SourcePreferences,
    // SY <--
) : ViewModel() {

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(smartSearchConfig: SmartSearchConfig?): SourcesViewModel
    }

    private val _events = Channel<Event>(Int.MAX_VALUE)
    val events = _events.receiveAsFlow()

    val useNewSourceNavigation by uiPreferences.useNewSourceNavigation.asState(viewModelScope)

    private val dialog = MutableStateFlow<Dialog?>(null)

    // KMK -->
    private val searchQuery = MutableStateFlow<String?>(null)
    private val nsfwOnly = MutableStateFlow(false)
    // KMK <--

    private val enabledSources = combine(
        // KMK -->
        searchQuery,
        nsfwOnly,
        // KMK <--
        getEnabledSources.subscribe(),
    ) { query, nsfw, sources ->
        // KMK -->
        val queryFilter: (String?) -> ((Source) -> Boolean) = { searchQuery ->
            filter@{ source ->
                if (searchQuery.isNullOrBlank()) return@filter true
                searchQuery.split(",").any {
                    val input = it.trim()
                    if (input.isEmpty()) return@any false
                    source.installedExtension?.name?.contains(input, ignoreCase = true) == true ||
                        source.name.contains(input, ignoreCase = true) ||
                        source.id == input.toLongOrNull()
                }
            }
        }
        sources
            .filter { !nsfw || it.installedExtension?.contentWarning?.let { cw -> cw != ContentWarning.SAFE } != false }
            .filter(queryFilter(query))
        // KMK <--
    }
        .catch {
            logcat(LogPriority.ERROR, it)
            _events.send(Event.FailedFetchingSources)
        }
        .flowOn(Dispatchers.IO)

    private data class PartialState(
        val sources: List<Source>,
        val dialog: Dialog?,
        val categoryInputs: CategoryInputs,
        val showLatest: Boolean,
        val dataSaverEnabled: Boolean,
    )

    private val partialState = combine(
        enabledSources,
        dialog,
        combine(
            getSourceCategories.subscribe(),
            getSourceCategoryAssignments.subscribe(),
            sourcePreferences.sourcesTabCategoriesFilter.changes(),
            sourcePreferences.sourcesTabShowCategoryCounts.changes(),
        ) { categories, assignments, filterCategorized, showCounts ->
            CategoryInputs(categories, assignments, filterCategorized, showCounts)
        },
        getShowLatest.subscribe(smartSearchConfig != null),
        sourcePreferences.dataSaver.changes(),
    ) { sources, dialog, categoryInputs, showLatest, dataSaver ->
        PartialState(
            sources = sources,
            dialog = dialog,
            categoryInputs = categoryInputs,
            showLatest = showLatest,
            dataSaverEnabled = dataSaver != DataSaver.NONE,
        )
    }

    val state: StateFlow<State> = combine(
        partialState,
        // KMK -->
        searchQuery,
        nsfwOnly,
        // KMK <--
    ) { partial, query, nsfw ->
        State(
            dialog = partial.dialog,
            isLoading = false,
            items = buildSourceSections(
                partial.sources,
                partial.categoryInputs.categories,
                partial.categoryInputs.assignments,
                partial.categoryInputs.filterCategorized,
                partial.categoryInputs.showCounts,
            ),
            // SY -->
            categories = partial.categoryInputs.categories,
            assignments = partial.categoryInputs.assignments,
            // SY <--
            showPin = smartSearchConfig == null,
            showLatest = partial.showLatest,
            dataSaverEnabled = partial.dataSaverEnabled,
            // KMK -->
            searchQuery = query,
            nsfwOnly = nsfw,
            // KMK <--
        )
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), State())

    // SY -->
    private data class CategoryInputs(
        val categories: List<SourceCategory>,
        val assignments: Map<Long, Set<Long>>,
        val filterCategorized: Boolean,
        val showCounts: Boolean,
    )

    private fun buildSourceSections(
        sources: List<Source>,
        categories: List<SourceCategory>,
        assignments: Map<Long, Set<Long>>,
        filterCategorized: Boolean,
        showCounts: Boolean,
    ): List<SourceUiModel> {
        val result = mutableListOf<SourceUiModel>()

        val lastUsed = sources.filter { it.isUsedLast }
        if (lastUsed.isNotEmpty()) {
            result += SourceUiModel.Header(LAST_USED_KEY, isCategory = false, key = "last_used")
            result += lastUsed.map { SourceUiModel.Item(it) }
        }

        val pinned = sources.filter { Pin.Pinned in it.pin && !it.isUsedLast }
        if (pinned.isNotEmpty()) {
            result += SourceUiModel.Header(PINNED_KEY, isCategory = false, key = "pinned")
            result += pinned.map { SourceUiModel.Item(it) }
        }

        categories.forEach { category ->
            val categorySources = sources.filter { category.id in (assignments[it.id] ?: emptySet()) }
            if (categorySources.isNotEmpty()) {
                result += SourceUiModel.Header(
                    category.name,
                    isCategory = true,
                    count = if (showCounts) categorySources.size else null,
                    categoryId = category.id,
                    key = "category-${category.id}",
                )
                result += categorySources.map { SourceUiModel.Item(it, categoryId = category.id) }
            }
        }

        val languageSources = sources
            .filter { Pin.Pinned !in it.pin && !it.isUsedLast }
            .filter { !filterCategorized || (assignments[it.id] ?: emptySet()).isEmpty() }
            .groupBy { it.lang }
            .toSortedMap { a, b ->
                when {
                    a.isEmpty() && b.isNotEmpty() -> 1
                    b.isEmpty() && a.isNotEmpty() -> -1
                    else -> a.compareTo(b, ignoreCase = true)
                }
            }
        languageSources.forEach { (lang, langSources) ->
            result += SourceUiModel.Header(lang, isCategory = false, key = "lang-$lang")
            result += langSources.map { SourceUiModel.Item(it) }
        }

        return result
    }
    // SY <--

    fun toggleSource(source: Source) {
        toggleSource.await(source)
    }

    fun togglePin(source: Source) {
        toggleSourcePin.await(source)
    }

    // SY -->
    fun toggleExcludeFromDataSaver(source: Source) {
        toggleExcludeFromDataSaver.await(source)
    }

    fun setSourceCategories(source: Source, categoryIds: Set<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            setSourceCategories.await(source, categoryIds)
        }
    }

    fun createCategory(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            when (createSourceCategory.await(name)) {
                CreateSourceCategory.Result.InvalidName -> _events.send(Event.InvalidCategoryName)
                else -> {}
            }
        }
    }

    fun showSourceCategoriesDialog(source: Source) {
        dialog.update { Dialog.SourceCategories(source) }
    }
    // SY <--

    fun showSourceDialog(source: Source) {
        dialog.update { Dialog.SourceLongClick(source) }
    }

    fun closeDialog() {
        dialog.update { null }
    }

    // KMK -->
    fun search(query: String?) {
        searchQuery.value = query
    }

    fun toggleNsfwOnly() {
        nsfwOnly.value = !nsfwOnly.value
    }
    // KMK <--

    sealed interface Event {
        data object FailedFetchingSources : Event

        // SY -->
        data object InvalidCategoryName : Event
        // SY <--
    }

    sealed class Dialog {
        data class SourceLongClick(val source: Source) : Dialog()
        data class SourceCategories(val source: Source) : Dialog()
    }

    @Immutable
    data class State(
        val dialog: Dialog? = null,
        val isLoading: Boolean = true,
        val items: List<SourceUiModel> = listOf(),
        // SY -->
        val categories: List<SourceCategory> = emptyList(),
        val assignments: Map<Long, Set<Long>> = emptyMap(),
        val showPin: Boolean = true,
        val showLatest: Boolean = false,
        val dataSaverEnabled: Boolean = false,
        // SY <--
        // KMK -->
        val searchQuery: String? = null,
        val nsfwOnly: Boolean = false,
        // KMK <--
    ) {
        val isEmpty = items.isEmpty()
    }

    companion object {
        const val PINNED_KEY = "pinned"
        const val LAST_USED_KEY = "last_used"
    }
}
