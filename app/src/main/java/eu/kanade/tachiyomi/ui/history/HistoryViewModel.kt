package eu.kanade.tachiyomi.ui.history

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Immutable
import androidx.compose.ui.util.fastFilter
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.core.util.insertSeparators
import eu.kanade.domain.manga.interactor.CheckDuplicateLibraryManga
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.sync.SyncStateBumper
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.presentation.history.HistoryUiModel
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.selection.selectionBounds
import eu.kanade.tachiyomi.util.lang.toLocalDate
import eu.kanade.tachiyomi.util.removeCovers
import komikun.entryfixes.DuplicateEntryFixes
import komikun.entryfixes.DuplicateRemovalContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import logcat.LogPriority
import mihon.core.common.utils.mutate
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.lang.SubscriberGate
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.RemoveHistory
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.service.HistoryPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class HistoryViewModel(
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val addTracks: AddTracks,
    private val getCategories: GetCategories,
    private val checkDuplicateLibraryManga: CheckDuplicateLibraryManga,
    private val getHistory: GetHistory,
    // KNS -->
    private val historyVisibleCounts: HistoryVisibleCounts,
    private val historyContinuation: HistoryContinuation,
    // KNS <--
    private val getManga: GetManga,
    private val getNextChapters: GetNextChapters,
    private val downloadManager: DownloadManager,
    private val libraryPreferences: LibraryPreferences,
    private val removeHistory: RemoveHistory,
    private val setMangaCategories: SetMangaCategories,
    private val updateManga: UpdateManga,
    private val sourceManager: SourceManager,
    // KMK -->
    private val historyPreferences: HistoryPreferences,
    // KMK <--
    // KUN -->
    private val syncStateBumper: SyncStateBumper,
    private val coverCache: CoverCache,
    // KUN <--
) : ViewModel() {

    private val subscriberGate = SubscriberGate()

    val snackbarHostState: SnackbarHostState = SnackbarHostState()

    private val _events: Channel<Event> = Channel(Channel.UNLIMITED)
    val events: Flow<Event> = _events.receiveAsFlow()

    private val searchQuery = MutableStateFlow<String?>(null)

    private val dialog = MutableStateFlow<Dialog?>(null)

    // KMK -->
    // First and last selected index in list
    private val selectedPositions: Array<Int> = arrayOf(-1, -1)

    private val selection = MutableStateFlow(emptySet<Long>())

    private val selectionMode = MutableStateFlow(false)
    // KMK <--

    private val history = combine(
        searchQuery,
        // KMK -->
        getHistoryItemPreferenceFlow()
            .distinctUntilChanged(),
        // KMK <--
        // KNS --> the global Smart Merge switch changes which chapters count (manga rules re-emit by themselves)
        libraryPreferences.smartScanlatorMerge.changes(),
        // KNS <--
    ) { query, itemPreferences, _ -> query to itemPreferences }
        .flatMapLatest { (query, pref) ->
            // KNS --> the cached counts depend on the global Smart Merge switch, which restarts this flow
            historyVisibleCounts.invalidate()
            // KNS <--
            getHistory.subscribe(
                query ?: "",
                // KMK -->
                // KNS --> filtered below on counts that follow the chapter visibility rule
                unfinishedManga = null,
                // KNS <--
                unfinishedChapter = pref.filterUnfinishedChapter.toBooleanOrNull(),
                nonLibraryEntries = pref.filterNonLibraryManga.toBooleanOrNull(),
                // KMK <--
                // KUN -->
                includedCategories = pref.filterIncludedCategories,
                excludedCategories = pref.filterExcludedCategories,
                inclusionWins = pref.filterInclusionWins,
                // KUN <--
            )
                // KNS -->
                // One row per manga before counting (the counts are per manga), and every chapter write
                // re-emits the query while reading: mapLatest drops a recount the next emission makes
                // obsolete instead of queueing it, which used to hold History back for seconds.
                .mapLatest { history ->
                    HistoryVisibleCounts.filterUnfinished(
                        historyVisibleCounts.apply(history.toLatestPerManga()),
                        pref.filterUnfinishedManga.toBooleanOrNull(),
                    )
                }
                // KNS <--
                .distinctUntilChanged()
                .catch { error ->
                    logcat(LogPriority.ERROR, error)
                    _events.send(Event.InternalError)
                    // KUN -->
                    // A catch that emitted nothing would complete the flow and leave the state on its
                    // initial, loading value, which continueReading() waits on forever.
                    emit(emptyList())
                    // KUN <--
                }
                .map { it.toList() }
                // KUN -->
                // The query orders by readAt DESC, id DESC and the mapper keeps that order, so the
                // first row of each manga is its latest read chapter.
                .map { it.toLatestPerManga() }
                // KUN <--
                .flowOn(Dispatchers.IO)
        }

    // KMK -->
    private val hasActiveFilters = getHistoryItemPreferenceFlow()
        .map { prefs ->
            listOf(
                prefs.filterUnfinishedManga,
                prefs.filterUnfinishedChapter,
                prefs.filterNonLibraryManga,
            )
                .any { it != TriState.DISABLED } ||
                // KUN -->
                prefs.filterIncludedCategories.isNotEmpty() ||
                prefs.filterExcludedCategories.isNotEmpty()
            // KUN <--
        }
        .distinctUntilChanged()
    // KMK <--

    val state: StateFlow<State> = combine(
        combine(
            searchQuery,
            history,
            dialog,
            // KMK -->
            selection,
            selectionMode,
            // KMK <--
        ) { searchQuery, history, dialog, selection, selectionMode ->
            State(
                searchQuery = searchQuery,
                // KMK -->
                list = history,
                isLoading = false,
                // KMK <--
                dialog = dialog,
                // KMK -->
                selection = selection,
                selectionMode = selectionMode,
                // KMK <--
            )
        },
        // KMK -->
        hasActiveFilters,
        // KMK <--
    ) { state, hasActiveFilters ->
        state.copy(hasActiveFilters = hasActiveFilters)
    }
        .stateIn(viewModelScope + subscriberGate, subscriberGate.whileSubscribed(5.seconds), State())

    // KNS -->
    private var continuationJob: Job? = null

    /**
     * Opens the chapter to continue with across the whole History the tab shows ([HistoryContinuation]).
     * A reselect while a search is still running is ignored, so one reselect opens one reader.
     */
    fun continueReading() {
        if (continuationJob?.isActive == true) return
        continuationJob = viewModelScope.launch {
            // KUN -->
            // The state starts out loading, and the tab can be reselected before the first history emission.
            val history = state.first { !it.isLoading }.list
            // KUN <--
            val chapter = withContext(Dispatchers.IO) { historyContinuation.find(history) }
            _events.send(Event.OpenChapter(chapter))
        }
    }
    // KNS <--

    /** Opens the next chapter that can be read, or the info sheet of the next one when none can be read now. */
    fun getNextChapterForManga(mangaId: Long, chapterId: Long) {
        viewModelScope.launch {
            val nextChapters = getNextChapters.await(mangaId, chapterId, onlyUnread = false)
            val readableChapter = nextChapters.firstReadable()
            val blockingChapter = nextChapters.firstOrNull()
            if (readableChapter == null && blockingChapter != null) {
                val manga = getManga.await(mangaId) ?: return@launch
                setDialog(Dialog.ChapterInfo(blockingChapter, manga.source))
            } else {
                _events.send(Event.OpenChapter(readableChapter))
            }
        }
    }

    private suspend fun List<Chapter>.firstReadable(): Chapter? {
        val manga = firstOrNull()?.let { getManga.await(it.mangaId) } ?: return null
        val now = Clock.System.now()
        return firstOrNull { downloadManager.isChapterReadable(it, manga, now) }
    }

    // KMK -->
    fun removeFromHistory(toDelete: List<HistoryWithRelations>) {
        // KUN -->
        // App-wide + non-cancellable: the removal is one database write that resets `read_at` and
        // queues the row for a server tombstone, and navigating away must not cancel it.
        appScope.launchNonCancellable {
            removeHistory.await(toDelete.map { it.id })
            // A history reset only writes the history rows, which does not touch the manga row, so
            // the sync delta would never upload it. History sync only: uploading an empty history
            // section while it is disabled would wipe the server history.
            syncStateBumper.bumpForHistoryRemoval(toDelete.map { it.mangaId })
        }
        // KUN <--
        toggleSelectionMode(false)
    }

    fun removeAllFromHistory(toDelete: List<HistoryWithRelations>) {
        // KUN -->
        appScope.launchNonCancellable {
            val mangaIds = toDelete.map { it.mangaId }.distinct()
            // The reset below is one statement over the manga, and it queues every row of those
            // manga for a tombstone, not only the latest entry the list showed.
            removeHistory.awaitManga(mangaIds)
            syncStateBumper.bumpForHistoryRemoval(mangaIds)
        }
        // KUN <--
        toggleSelectionMode(false)
    }
    // KMK <--

    fun removeAllHistory() {
        viewModelScope.launch {
            val result = removeHistory.awaitAll()
            // KUN -->
            // "Clear all" queues every entry exactly like a selection does, so it propagates through
            // the same `history` tombstones: the queue is the rows themselves, so nothing unbounded
            // has to be persisted per entry. Nothing is bumped either: the tombstones are the
            // channel, and raising the sync version of every manga in the library is a much larger
            // write that the endpoint no longer needs.
            // KUN <--
            if (!result) return@launch
            _events.send(Event.HistoryCleared)
        }
        toggleSelectionMode(false)
    }

    fun updateSearchQuery(query: String?) {
        searchQuery.update { query }
    }

    fun setDialog(dialog: Dialog?) {
        this.dialog.update { dialog }
    }

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(): List<Category> {
        return getCategories.await().filterNot { it.isSystemCategory }
    }

    private fun moveMangaToCategory(mangaId: Long, categories: Category?) {
        val categoryIds = listOfNotNull(categories).map { it.id }
        moveMangaToCategory(mangaId, categoryIds)
    }

    private fun moveMangaToCategory(mangaId: Long, categoryIds: List<Long>) {
        viewModelScope.launch {
            setMangaCategories.await(mangaId, categoryIds)
        }
    }

    fun moveMangaToCategoriesAndAddToLibrary(manga: Manga, categories: List<Long>) {
        moveMangaToCategory(manga.id, categories)
        if (manga.favorite) return

        viewModelScope.launch {
            updateManga.awaitUpdateFavorite(manga.id, true)
        }
    }

    private suspend fun getMangaCategoryIds(manga: Manga): List<Long> {
        return getCategories.await(manga.id)
            .map { it.id }
    }

    fun addFavorite(mangaId: Long) {
        viewModelScope.launch {
            val manga = getManga.await(mangaId) ?: return@launch

            // KNS -->
            val check = checkDuplicateLibraryManga(manga)
            if (check.duplicates.isNotEmpty()) {
                dialog.update { Dialog.DuplicateManga(check.manga, check.duplicates, check.chapterCount) }
                return@launch
            }
            // KNS <--

            addFavorite(manga)
        }
    }

    fun addFavorite(manga: Manga) {
        viewModelScope.launch {
            // Move to default category if applicable
            val categories = getCategories()
            val defaultCategoryId = libraryPreferences.defaultCategory.get().toLong()
            val defaultCategory = categories.find { it.id == defaultCategoryId }

            when {
                // Default category set
                defaultCategory != null -> {
                    val result = updateManga.awaitUpdateFavorite(manga.id, true)
                    if (!result) return@launch
                    moveMangaToCategory(manga.id, defaultCategory)
                }

                // Automatic 'Default' or no categories
                defaultCategoryId == 0L || categories.isEmpty() -> {
                    val result = updateManga.awaitUpdateFavorite(manga.id, true)
                    if (!result) return@launch
                    moveMangaToCategory(manga.id, null)
                }

                // Choose a category
                else -> showChangeCategoryDialog(manga)
            }

            // Sync with tracking services if applicable
            appScope.launch { addTracks.bindEnhancedTrackers(manga, sourceManager.getOrStub(manga.source)) }
        }
    }

    fun showMigrateDialog(target: Manga, current: Manga) {
        dialog.update { Dialog.Migrate(target = target, current = current) }
    }

    // KUN -->
    fun removeDuplicateFromLibrary(manga: Manga) {
        viewModelScope.launch {
            val currentDialog = dialog.value as? Dialog.DuplicateManga ?: return@launch
            val result = DuplicateEntryFixes.removeDuplicate(
                duplicates = currentDialog.duplicates,
                target = currentDialog.manga,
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
            val stillCurrent = dialog.value as? Dialog.DuplicateManga ?: return@launch
            if (stillCurrent.manga.id != currentDialog.manga.id) return@launch
            val remaining = DuplicateEntryFixes.withoutDuplicate(stillCurrent.duplicates, stillCurrent.manga, manga)
            when (DuplicateEntryFixes.continuation(remaining, bulk = false)) {
                DuplicateRemovalContinuation.Stay -> dialog.update {
                    if (it is Dialog.DuplicateManga && it.manga.id == currentDialog.manga.id) {
                        it.copy(duplicates = remaining)
                    } else {
                        it
                    }
                }
                DuplicateRemovalContinuation.Dismiss -> dialog.update { null }
                is DuplicateRemovalContinuation.ContinueBulk -> dialog.update { null }
            }
        }
    }
    // KUN <--

    private fun showChangeCategoryDialog(manga: Manga) {
        viewModelScope.launch {
            val categories = getCategories()
            val selection = getMangaCategoryIds(manga)
            dialog.update {
                Dialog.ChangeCategory(
                    manga = manga,
                    initialSelection = categories.mapAsCheckboxState { it.id in selection }.toList(),
                )
            }
        }
    }

    // KMK -->
    data class HistorySelectionOptions(
        val selected: Boolean,
        val fromLongPress: Boolean = false,
    )

    fun toggleSelection(
        item: HistoryWithRelations,
        selectionOptions: HistorySelectionOptions,
    ) {
        val (selected, fromLongPress) = selectionOptions
        val list = state.value.list

        val newSelection = selection.updateAndGet { currentSelection ->
            if (item.chapterId in currentSelection == selected) return@updateAndGet currentSelection
            val selectedIndex = list.indexOfFirst { it.chapterId == item.chapterId }
            if (selectedIndex < 0) return@updateAndGet currentSelection

            currentSelection.mutate { selection ->
                list.run {
                    // KMK -->
                    // The list can change between two selections (reload, search, filter), so read the first and
                    // last selected index from it rather than trusting the ones stored at the last selection. A
                    // selection whose items are all out of the list counts as a first one.
                    // KUN: the two lookups live in `selectionBounds`, which is unit-tested.
                    val bounds = selectionBounds({ it.chapterId }, selection)
                    selectedPositions[0] = bounds.first
                    selectedPositions[1] = bounds.last
                    val firstSelection = bounds.isEmpty
                    // KMK <--
                    if (selected) selection.add(item.chapterId) else selection.remove(item.chapterId)

                    if (firstSelection) {
                        // Since it can go into selectionMode from toolbar (without long press), we need to set both positions here
                        selectedPositions[0] = selectedIndex
                        selectedPositions[1] = selectedIndex
                    } else if (selected && fromLongPress) {
                        // Try to select the items in-between when possible
                        val range: IntRange
                        if (selectedIndex < selectedPositions[0]) {
                            range = selectedIndex + 1..<selectedPositions[0]
                            selectedPositions[0] = selectedIndex
                        } else if (selectedIndex > selectedPositions[1]) {
                            range = (selectedPositions[1] + 1)..<selectedIndex
                            selectedPositions[1] = selectedIndex
                        } else {
                            // Just select itself
                            range = IntRange.EMPTY
                        }

                        range.forEach {
                            val inBetweenItem = get(it)
                            if (inBetweenItem.chapterId !in selection) {
                                selection.add(inBetweenItem.chapterId)
                            }
                        }
                    } else if (!fromLongPress) {
                        if (!selected) {
                            if (selectedIndex == selectedPositions[0]) {
                                selectedPositions[0] = indexOfFirst { it.chapterId in selection }
                            } else if (selectedIndex == selectedPositions[1]) {
                                selectedPositions[1] = indexOfLast { it.chapterId in selection }
                            }
                        } else {
                            if (selectedIndex < selectedPositions[0]) {
                                selectedPositions[0] = selectedIndex
                            } else if (selectedIndex > selectedPositions[1]) {
                                selectedPositions[1] = selectedIndex
                            }
                        }
                    }
                }
            }
        }
        selectionMode.value = selected || newSelection.isNotEmpty()
    }

    fun toggleAllSelection(selected: Boolean) {
        val list = state.value.list
        selection.value = if (selected) {
            list.mapTo(mutableSetOf()) { it.chapterId }
        } else {
            emptySet()
        }
        selectedPositions[0] = -1
        selectedPositions[1] = -1
        selectionMode.value = selected
    }

    fun invertSelection() {
        val list = state.value.list
        selection.update { currentSelection ->
            currentSelection.mutate { selection ->
                list.forEach { item ->
                    if (!selection.remove(item.chapterId)) selection.add(item.chapterId)
                }
            }
        }
        selectedPositions[0] = -1
        selectedPositions[1] = -1
    }

    fun toggleSelectionMode(newMode: Boolean? = null) {
        if (newMode == false || selectionMode.value) {
            toggleAllSelection(false)
        } else {
            selectionMode.value = newMode ?: !selectionMode.value
        }
    }
    // KMK <--

    // KMK -->
    private fun getHistoryItemPreferenceFlow(): Flow<ItemPreferences> {
        return combine(
            historyPreferences.filterUnfinishedManga.changes(),
            historyPreferences.filterUnfinishedChapter.changes(),
            historyPreferences.filterNonLibraryManga.changes(),
            // KUN -->
            historyPreferences.filterIncludedCategories.changes(),
            historyPreferences.filterExcludedCategories.changes(),
            // KUN <--
        ) { unfinishedManga, unfinishedChapter, nonLibraryManga, includedCategories, excludedCategories ->
            ItemPreferences(
                // KUN -->
                filterUnfinishedManga = unfinishedManga,
                filterUnfinishedChapter = unfinishedChapter,
                filterNonLibraryManga = nonLibraryManga,
                filterIncludedCategories = includedCategories,
                filterExcludedCategories = excludedCategories,
                // KUN <--
            )
        }
            // KUN -->
            // The precedence flag is combined on afterwards so every slot above stays typed and
            // named; an array-index `combine` could swap the two List<Long> slots silently.
            .combine(historyPreferences.filterCategoryInclusionWins.changes()) { preferences, inclusionWins ->
                preferences.copy(filterInclusionWins = inclusionWins)
            }
        // KUN <--
    }

    fun showFilterDialog() {
        dialog.update { Dialog.FilterSheet }
    }

    @Immutable
    private data class ItemPreferences(
        val filterUnfinishedManga: TriState,
        val filterUnfinishedChapter: TriState,
        val filterNonLibraryManga: TriState,
        // KUN -->
        val filterIncludedCategories: List<Long>,
        val filterExcludedCategories: List<Long>,
        /** Filled in by the precedence combine in [getHistoryItemPreferenceFlow]. */
        val filterInclusionWins: Boolean = false,
        // KUN <--
    )
    // KMK <--

    @Immutable
    data class State(
        val searchQuery: String? = null,
        // KMK -->
        val list: List<HistoryWithRelations> = listOf(),
        val isLoading: Boolean = true,
        // KMK <--
        val dialog: Dialog? = null,
        // KMK -->
        val selection: Set<Long> = emptySet(),
        val hasActiveFilters: Boolean = false,
        val selectionMode: Boolean = false,
    ) {
        val selected
            get() = list.fastFilter { it.chapterId in selection }

        fun getUiModel() = list.toHistoryUiModels()
    }
    // KMK <--

    sealed interface Dialog {
        data object DeleteAll : Dialog
        // KMK -->
        data class Delete(val histories: List<HistoryWithRelations>) : Dialog {
            constructor(history: HistoryWithRelations) : this(listOf(history))
        }
        // KMK <--
        data class DuplicateManga(
            val manga: Manga,
            val duplicates: List<MangaWithChapterCount>,
            // KNS -->
            val incomingChapterCount: Long? = null,
            // KNS <--
        ) : Dialog
        data class ChangeCategory(
            val manga: Manga,
            val initialSelection: List<CheckboxState<Category>>,
        ) : Dialog
        data class Migrate(val target: Manga, val current: Manga) : Dialog
        // KMK -->
        data object FilterSheet : Dialog
        // KMK <--
        data class ChapterInfo(val chapter: Chapter, val source: Long) : Dialog
    }

    // KMK -->
    private fun TriState.toBooleanOrNull(): Boolean? {
        return when (this) {
            TriState.DISABLED -> null
            TriState.ENABLED_IS -> true
            TriState.ENABLED_NOT -> false
        }
    }
    // KMK <--

    sealed interface Event {
        data class OpenChapter(val chapter: Chapter?) : Event
        data object InternalError : Event
        data object HistoryCleared : Event
    }
}

// KUN -->
// The per-manga pick happens here, after the query's readAt DESC, id DESC order, because SQLite's
// bare-column `MAX()` rule leaves the surviving chapter of two rows read at the same time unspecified.
internal fun List<HistoryWithRelations>.toLatestPerManga(): List<HistoryWithRelations> =
    distinctBy { it.mangaId }

/**
 * One [HistoryUiModel.Header] per read date, with the rows in the order the history query returned them.
 */
internal fun List<HistoryWithRelations>.toHistoryUiModels(): List<HistoryUiModel> {
    // The history queries only return positive read dates; the filter is the mapper's guard, so a
    // null can never be listed under the previous day's header.
    return filter { it.readAt != null }
        .map { HistoryUiModel.Item(it) }
        .insertSeparators { before, after ->
            val beforeDate = before?.item?.readAt?.toLocalDate()
            val afterDate = after?.item?.readAt?.toLocalDate()
            when {
                beforeDate != afterDate && afterDate != null -> HistoryUiModel.Header(afterDate)
                // Return null to avoid adding a separator between two items.
                else -> null
            }
        }
}
// KUN <--

// KNS -->
/** How many different manga were read on each day, not how many chapters. */
internal fun List<HistoryUiModel>.mangaCountByDate(): Map<kotlinx.datetime.LocalDate, Int> =
    filterIsInstance<HistoryUiModel.Item>()
        .groupBy { it.item.readAt?.toLocalDate() }
        .entries
        .mapNotNull { (date, items) -> date?.let { it to items.distinctBy { item -> item.item.mangaId }.size } }
        .toMap()
// KNS <--
