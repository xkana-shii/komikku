package eu.kanade.tachiyomi.ui.browse.source.browse

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.navigation3.runtime.result.ResultEffect
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.browse.BrowseSourceContent
import eu.kanade.presentation.browse.MissingSourceScreen
import eu.kanade.presentation.browse.components.BrowseSourceToolbar
import eu.kanade.presentation.browse.components.BulkFavoriteDialogs
import eu.kanade.presentation.browse.components.RemoveMangaDialog
import eu.kanade.presentation.browse.components.SavedSearchCreateDialog
import eu.kanade.presentation.browse.components.SavedSearchDeleteDialog
import eu.kanade.presentation.browse.components.SavedSearchRenameDialog
import eu.kanade.presentation.browse.components.SavedSearchUpdateDialog
import eu.kanade.presentation.browse.components.SourceFeedAddDialog
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.components.BulkSelectionToolbar
import eu.kanade.presentation.manga.CheckingDuplicatesDialog
import eu.kanade.presentation.manga.DuplicateCheckFailedDialog
import eu.kanade.presentation.manga.DuplicateMangaDialog
import eu.kanade.tachiyomi.source.getHomeUrlOrNull
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MangaDex
import eu.kanade.tachiyomi.ui.base.place.rememberSavedPlace
import eu.kanade.tachiyomi.ui.browse.BulkFavoriteViewModel
import eu.kanade.tachiyomi.ui.browse.source.SmartSearchConfig
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.Listing
import eu.kanade.tachiyomi.util.system.toast
import exh.source.getMainSource
import exh.source.isEhBasedSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import mihon.core.navigation.BrowseSourceRoute
import mihon.core.navigation.CategoryRoute
import mihon.core.navigation.LocalAssistUrl
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaDexFollowsRoute
import mihon.core.navigation.MangaRoute
import mihon.core.navigation.SmartSearchRoute
import mihon.core.navigation.SourcePreferencesRoute
import mihon.core.navigation.WebViewRoute
import mihon.feature.migration.dialog.MigrateMangaDialog
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.Verified
import mihon.icons.materialsymbols.roundedfilled.Favorite
import mihon.presentation.core.util.collectAsLazyPagingItems
import tachiyomi.core.common.Constants
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.source.local.LocalSource

@Composable
fun BrowseSourceScreen(
    sourceId: Long,
    listingQuery: String?,
    // SY -->
    filtersJson: String? = null,
    savedSearch: Long? = null,
    /** being set when called from [SmartSearchRoute] or when click on a manga from this screen
     * which was previously opened from `SmartSearchScreen` */
    smartSearchConfig: SmartSearchConfig? = null,
    // SY <--
    // KNS -->
    initialGenre: String? = null,
    // KNS <--
    // KUN -->
    titleDerived: Boolean = false,
    // KUN <--
) {
    // KNS -->
    val place = rememberSavedPlace(BrowsePlace.serializer())
    // KNS <--
    val viewModel =
        assistedMetroViewModel<BrowseSourceViewModel, BrowseSourceViewModel.Factory> {
            create(
                sourceId = sourceId,
                listingQuery = listingQuery,
                // SY -->
                filtersJson = filtersJson,
                savedSearch = savedSearch,
                // SY <--
                // KUN -->
                titleDerived = titleDerived,
                // KUN <--
                // KNS -->
                restoredPlace = place.restored,
                // KNS <--
            )
        }
    // KNS -->
    SideEffect { place.capture = viewModel::currentPlace }
    // KNS <--
    val state by viewModel.state.collectAsState()
    // SY -->
    val savedSearches by viewModel.savedSearches.collectAsState()
    // SY <--

    val navigator = LocalNavigator.current
    val setAssistUrl = LocalAssistUrl.current
    val navigateUp: () -> Unit = {
        when {
            !state.isUserQuery && state.toolbarQuery != null -> viewModel.setToolbarQuery(null)
            else -> navigator.pop()
        }
    }

    // SY -->
    val context = LocalContext.current
    // SY <--

    val source = state.source
    if (source == null) {
        LoadingScreen()
        return
    }

    if (source is StubSource) {
        MissingSourceScreen(
            source = source,
            navigateUp = navigateUp,
        )
        return
    }

    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val uriHandler = LocalUriHandler.current
    val snackbarHostState = remember { SnackbarHostState() }

    val onHelpClick = { uriHandler.openUri(LocalSource.HELP_URL) }
    val onWebViewClick = f@{
        val httpSource = source as? HttpSource ?: return@f
        // KMK -->
        // An extension that fails to give its URL would crash the app
        val url = httpSource.getHomeUrlOrNull() ?: return@f
        // KMK <--
        navigator.push(
            WebViewRoute(
                url = url,
                initialTitle = httpSource.name,
                sourceId = httpSource.id,
            ),
        )
    }

    // KMK -->
    val bulkFavoriteViewModel = metroViewModel<BulkFavoriteViewModel>()
    val bulkFavoriteState by bulkFavoriteViewModel.state.collectAsState()

    BackHandler(enabled = bulkFavoriteState.selectionMode) {
        bulkFavoriteViewModel.backHandler()
    }
    // KMK <--

    LaunchedEffect(source) {
        // KMK -->
        setAssistUrl((source as? HttpSource)?.getHomeUrlOrNull())
        // KMK <--
    }
    // KNS --> Apply a feed-origin genre after the source is ready; preserve it across stack restoration.
    // Only once: coming back to this screen would search again and lose the place in the results.
    var genreApplied by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(source, initialGenre) {
        if (initialGenre != null && !genreApplied) {
            genreApplied = true
            viewModel.searchGenre(initialGenre)
        }
    }
    // KNS <--

    // KMK -->
    // Komikku's MangaDex, which the follows need, not the extension's own source kept when building it failed
    val isMangaDex = source.getMainSource<MangaDex>() != null
    // KMK <--

    // KMK -->
    val mangaList = viewModel.mangaPagerFlowFlow.collectAsLazyPagingItems()
    // KMK <--

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surface)
                    .pointerInput(Unit) {},
            ) {
                // KMK -->
                if (bulkFavoriteState.selectionMode) {
                    BulkSelectionToolbar(
                        selectedCount = bulkFavoriteState.selection.size,
                        isRunning = bulkFavoriteState.isRunning,
                        onClickClearSelection = bulkFavoriteViewModel::toggleSelectionMode,
                        onChangeCategoryClick = bulkFavoriteViewModel::addFavorite,
                        onSelectAll = {
                            mangaList.itemSnapshotList.items
                                .map { it.value.first }
                                .forEach { bulkFavoriteViewModel.select(it) }
                        },
                        onReverseSelection = {
                            mangaList.itemSnapshotList.items
                                .map { it.value.first }
                                .let { bulkFavoriteViewModel.reverseSelection(it) }
                        },
                    )
                } else {
                    // KMK <--
                    BrowseSourceToolbar(
                        searchQuery = state.toolbarQuery,
                        onSearchQueryChange = viewModel::setToolbarQuery,
                        source = source,
                        displayMode = viewModel.displayMode
                            // KMK -->
                            .takeIf {
                                !source.isEhBasedSource() || !viewModel.ehentaiBrowseDisplayMode
                            },
                        // KMK <--
                        onDisplayModeChange = { viewModel.displayMode = it },
                        navigateUp = navigateUp,
                        onWebViewClick = onWebViewClick,
                        onHelpClick = onHelpClick,
                        // KMK -->
                        onToggleIncognito = viewModel::toggleIncognitoMode,
                        // KUN -->
                        onSettingsClick = {
                            navigator.push(SourcePreferencesRoute(sourceId))
                        },
                        // KUN <--
                        // KMK <--
                        onSearch = viewModel::search,
                        // KMK -->
                        toggleSelectionMode = bulkFavoriteViewModel::toggleSelectionMode,
                        isRunning = bulkFavoriteState.isRunning,
                        // KMK <--
                    )
                }

                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = MaterialTheme.padding.small),
                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                ) {
                    FilterChip(
                        selected = state.listing == Listing.Popular,
                        onClick = {
                            viewModel.resetFilters()
                            viewModel.setListing(Listing.Popular)
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = MaterialSymbols.RoundedFilled.Favorite,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(FilterChipDefaults.IconSize),
                            )
                        },
                        label = {
                            Text(text = stringResource(MR.strings.popular))
                        },
                    )
                    if (source.supportsLatest) {
                        FilterChip(
                            selected = state.listing == Listing.Latest,
                            onClick = {
                                viewModel.resetFilters()
                                viewModel.setListing(Listing.Latest)
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Verified,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(FilterChipDefaults.IconSize),
                                )
                            },
                            label = {
                                Text(text = stringResource(MR.strings.latest))
                            },
                        )
                    }
                    if (/* SY --> */ state.filterable /* SY <-- */) {
                        FilterChip(
                            selected = state.listing is Listing.Search &&
                                // KMK -->
                                (state.listing as Listing.Search).savedSearchId == null,
                            // KMK <--
                            onClick = viewModel::openFilterSheet,
                            leadingIcon = {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.FilterList,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(FilterChipDefaults.IconSize),
                                )
                            },
                            label = {
                                // SY -->
                                Text(
                                    text = if (state.filters.isNotEmpty()) {
                                        stringResource(MR.strings.action_filter)
                                    } else {
                                        stringResource(MR.strings.action_search)
                                    },
                                )
                                // SY <--
                            },
                        )
                    }
                    // KMK -->
                    savedSearches.forEach { savedSearch ->
                        FilterChip(
                            selected = state.listing is Listing.Search &&
                                (state.listing as Listing.Search).savedSearchId == savedSearch.id,
                            onClick = {
                                viewModel.onSavedSearch(savedSearch) {
                                    context.toast(it)
                                }
                            },
                            label = {
                                Text(
                                    text = savedSearch.name,
                                )
                            },
                        )
                    }
                    // KMK <--
                }

                HorizontalDivider()
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { paddingValues ->
        BrowseSourceContent(
            source = source,
            mangaList = mangaList,
            columns = viewModel.getColumnsPreference(LocalConfiguration.current.orientation),
            // SY -->
            ehentaiBrowseDisplayMode = viewModel.ehentaiBrowseDisplayMode,
            // SY <--
            displayMode = viewModel.displayMode,
            showContentRatingBadge = viewModel.showContentRatingBadge,
            snackbarHostState = snackbarHostState,
            contentPadding = paddingValues,
            onWebViewClick = onWebViewClick,
            onHelpClick = { uriHandler.openUri(Constants.URL_HELP) },
            onLocalSourceHelpClick = onHelpClick,
            onMangaClick = { manga ->
                // KMK -->
                if (bulkFavoriteState.selectionMode) {
                    bulkFavoriteViewModel.toggleSelection(manga)
                } else {
                    // KMK <--
                    navigator.push(
                        MangaRoute(
                            mangaId = manga.id,
                            // KMK -->
                            // Finding the entry to be merged to, so we don't want to expand description
                            // so that user can see the `Merge to another` button
                            fromSource = smartSearchConfig == null,
                            // KMK <--
                            smartSearchTitle = smartSearchConfig?.origTitle,
                            smartSearchMangaId = smartSearchConfig?.origMangaId,
                            // KUN -->
                            smartSearchSourceId = smartSearchConfig?.origSourceId,
                            // KUN <--
                        ),
                    )
                }
            },
            onMangaLongClick = { manga ->
                // KMK -->
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                if (bulkFavoriteState.selectionMode) {
                    navigator.push(MangaRoute(manga.id, true))
                } else {
                    // KMK <--
                    // KNS --> Preserve the duplicate check when adding a single manga.
                    viewModel.addRemoveManga(manga)
                    // KNS <--
                }
            },
            // KMK -->
            selection = bulkFavoriteState.selection,
            // KMK <--
        )
    }

    val onDismissRequest = { viewModel.setDialog(null) }
    when (val dialog = state.dialog) {
        // KNS -->
        BrowseSourceViewModel.Dialog.CheckingDuplicates -> {
            CheckingDuplicatesDialog(onDismissRequest = viewModel::cancelDuplicateCheck)
        }
        is BrowseSourceViewModel.Dialog.DuplicateCheckFailed -> {
            DuplicateCheckFailedDialog(
                onDismissRequest = onDismissRequest,
                onRetry = { viewModel.addRemoveManga(dialog.manga) },
            )
        }
        // KNS <--
        is BrowseSourceViewModel.Dialog.Filter -> {
            SourceFilterDialog(
                onDismissRequest = onDismissRequest,
                filters = state.filters,
                onReset = viewModel::resetFilters,
                // KUN -->
                onFilter = {
                    viewModel.search(filters = state.filters)
                },
                // KUN <--
                onUpdate = viewModel::setFilters,
                // SY -->
                startExpanded = viewModel.startExpanded,
                onSave = viewModel::onSaveSearch,
                savedSearches = savedSearches,
                onSavedSearch = { search ->
                    viewModel.onSavedSearch(search) {
                        context.toast(it)
                    }
                },
                onSavedSearchRename = viewModel::onSavedSearchRename,
                onSavedSearchUpdate = viewModel::onSavedSearchUpdate,
                onSavedSearchAddToFeed = { search ->
                    viewModel.onSavedSearchAddToFeed(search) {
                        context.toast(it)
                    }
                },
                onSavedSearchDelete = viewModel::onSavedSearchDelete,
                onSavedSearchReorder = viewModel::onSavedSearchReorder,
                // KMK -->
                onSavedSearchPressDesc = stringResource(KMR.strings.saved_searches_delete),
                // KMK <--
                openMangaDexRandom = if (/* KMK --> */ isMangaDex /* KMK <-- */) {
                    {
                        viewModel.onMangaDexRandom {
                            // KUN -->
                            onDismissRequest()
                            // KUN <--
                            navigator.replace(
                                BrowseSourceRoute(
                                    sourceId,
                                    "id:$it",
                                ),
                            )
                        }
                    }
                } else {
                    null
                },
                openMangaDexFollows = if (/* KMK --> */ isMangaDex /* KMK <-- */) {
                    {
                        // KMK -->
                        // navigator.replace(MangaDexFollowsRoute(sourceId))
                        // KUN -->
                        onDismissRequest()
                        // KUN <--
                        navigator.push(MangaDexFollowsRoute(sourceId))
                        // KMK <--
                    }
                } else {
                    null
                },
                // SY <--
            )
        }
        is BrowseSourceViewModel.Dialog.AddDuplicateManga -> {
            DuplicateMangaDialog(
                duplicates = dialog.duplicates,
                onDismissRequest = onDismissRequest,
                onConfirm = { viewModel.addFavorite(dialog.manga) },
                // KUN -->
                onOpenManga = {
                    onDismissRequest()
                    navigator.push(MangaRoute(it.id))
                },
                // KUN <--
                onMigrate = { viewModel.setDialog(BrowseSourceViewModel.Dialog.Migrate(dialog.manga, it)) },
                // KMK -->
                targetManga = dialog.manga,
                // KMK <--
                // KNS -->
                incomingChapterCount = dialog.incomingChapterCount,
                // KNS <--
            )
        }

        is BrowseSourceViewModel.Dialog.Migrate -> {
            MigrateMangaDialog(
                current = dialog.current,
                target = dialog.target,
                // Initiated from the context of [dialog.target] so we show [dialog.current].
                onClickTitle = { navigator.push(MangaRoute(dialog.current.id)) },
                onDismissRequest = onDismissRequest,
            )
        }
        is BrowseSourceViewModel.Dialog.RemoveManga -> {
            RemoveMangaDialog(
                onDismissRequest = onDismissRequest,
                onConfirm = {
                    viewModel.changeMangaFavorite(dialog.manga)
                },
                mangaToRemove = dialog.manga,
            )
        }
        is BrowseSourceViewModel.Dialog.ChangeMangaCategory -> {
            ChangeCategoryDialog(
                initialSelection = dialog.initialSelection,
                onDismissRequest = onDismissRequest,
                onEditCategories = { navigator.push(CategoryRoute) },
                onConfirm = { include, _ ->
                    viewModel.changeMangaFavorite(dialog.manga)
                    viewModel.moveMangaToCategories(dialog.manga, include)
                },
            )
        }
        is BrowseSourceViewModel.Dialog.CreateSavedSearch -> SavedSearchCreateDialog(
            onDismissRequest = onDismissRequest,
            currentSavedSearches = dialog.currentSavedSearches,
            saveSearch = { name ->
                viewModel.saveSearch(name) { context.toast(it) }
            },
        )
        is BrowseSourceViewModel.Dialog.DeleteSavedSearch -> SavedSearchDeleteDialog(
            onDismissRequest = onDismissRequest,
            name = dialog.name,
            deleteSavedSearch = {
                viewModel.deleteSearch(dialog.idToDelete)
            },
        )
        is BrowseSourceViewModel.Dialog.RenameSavedSearch -> SavedSearchRenameDialog(
            onDismissRequest = onDismissRequest,
            name = dialog.name,
            renameSavedSearch = { name ->
                viewModel.renameSearch(dialog.id, name) { context.toast(it) }
            },
        )
        is BrowseSourceViewModel.Dialog.UpdateSavedSearch -> SavedSearchUpdateDialog(
            onDismissRequest = onDismissRequest,
            updateSavedSearch = {
                viewModel.updateSearch(dialog.name) { context.toast(it) }
            },
        )
        is BrowseSourceViewModel.Dialog.AddFeed -> SourceFeedAddDialog(
            onDismissRequest = onDismissRequest,
            name = dialog.name,
            addFeed = {
                viewModel.createFeed(dialog.feedId)
                onDismissRequest()
            },
        )
        else -> {}
    }

    // KMK -->
    // Bulk-favorite actions only
    BulkFavoriteDialogs(
        bulkFavoriteViewModel = bulkFavoriteViewModel,
        dialog = bulkFavoriteState.dialog,
    )
    // KMK <--

    ResultEffect<BrowseSearchEvent> {
        // KUN -->
        if (it.genre) {
            viewModel.searchGenre(it.query)
        } else {
            viewModel.search(it.query)
        }
        // KUN <--
    }
}

data class BrowseSearchEvent(
    val query: String,
    val genre: Boolean = false,
)
