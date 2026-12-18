package eu.kanade.tachiyomi.ui.browse.source.feed

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.browse.MissingSourceScreen
import eu.kanade.presentation.browse.SourceFeedOrderScreen
import eu.kanade.presentation.browse.SourceFeedScreen
import eu.kanade.presentation.browse.SourceFeedUI
import eu.kanade.presentation.browse.components.BulkFavoriteDialogs
import eu.kanade.presentation.browse.components.FeedActionsDialog
import eu.kanade.presentation.browse.components.SavedSearchDeleteDialog
import eu.kanade.presentation.browse.components.SavedSearchRenameDialog
import eu.kanade.presentation.browse.components.SavedSearchUpdateDialog
import eu.kanade.presentation.browse.components.SourceFeedAddDialog
import eu.kanade.presentation.browse.components.SourceFeedDeleteDialog
import eu.kanade.presentation.more.settings.screen.SettingsEhScreen
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.baseUrlOrNull
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.browse.BulkFavoriteViewModel
import eu.kanade.tachiyomi.ui.browse.source.browse.SourceFilterDialog
import eu.kanade.tachiyomi.util.system.toast
import exh.source.anyIs
import exh.source.isEhBasedSource
import exh.util.nullIfBlank
import mihon.app.di.appGraph
import mihon.core.navigation.BrowseSourceRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaDexFollowsRoute
import mihon.core.navigation.MangaRoute
import mihon.core.navigation.Navigator
import mihon.core.navigation.SourcePreferencesRoute
import mihon.core.navigation.WebViewRoute
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.interactor.GetRemoteManga
import tachiyomi.domain.source.model.SavedSearch
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen

@Composable
fun SourceFeedScreen(sourceId: Long) {
    val viewModel = assistedMetroViewModel<SourceFeedViewModel, SourceFeedViewModel.Factory> {
        create(sourceId = sourceId)
    }
    val state by viewModel.state.collectAsState()
    val navigator = LocalNavigator.current
    val context = LocalContext.current

    // KMK -->
    val source = state.source
    if (source == null) {
        LoadingScreen()
        return
    }

    if (source is StubSource) {
        MissingSourceScreen(
            source = source,
            navigateUp = navigator::pop,
        )
        return
    }

    LaunchedEffect(navigator.current) {
        // Reset filters & reload saved-searches when screen is navigated back to
        viewModel.resetFilters()
    }

    val bulkFavoriteViewModel = metroViewModel<BulkFavoriteViewModel>()
    val bulkFavoriteState by bulkFavoriteViewModel.state.collectAsState()
    val showingFeedOrderScreen = rememberSaveable { mutableStateOf(false) }

    val isHentaiEnabled: Boolean = LocalContext.current.appGraph.exhPreferences.isHentaiEnabled.get()
    val isConfigurableSource = source.anyIs<ConfigurableSource>() ||
        (source.isEhBasedSource() && isHentaiEnabled)

    val haptic = LocalHapticFeedback.current

    BackHandler(enabled = bulkFavoriteState.selectionMode || showingFeedOrderScreen.value) {
        when {
            bulkFavoriteState.selectionMode -> bulkFavoriteViewModel.backHandler()
            showingFeedOrderScreen.value -> showingFeedOrderScreen.value = false
        }
    }
    Crossfade(
        targetState = showingFeedOrderScreen.value,
        label = "feed_order_crossfade",
    ) { targetState ->
        if (targetState) {
            SourceFeedOrderScreen(
                state = state,
                onClickDelete = viewModel::openDeleteFeed,
                onChangeOrder = viewModel::changeOrder,
                navigateUp = { showingFeedOrderScreen.value = false },
            )
        } else {
            // KMK <--
            SourceFeedScreen(
                name = source.name,
                isLoading = state.isLoading,
                items = state.items,
                hasFilters = state.filters.isNotEmpty(),
                onFabClick = viewModel::openFilterSheet,
                onClickBrowse = { onBrowseClick(navigator, source) },
                onClickLatest = { onLatestClick(navigator, source) },
                onClickSavedSearch = { onSavedSearchClick(navigator, source, it) },
                // KMK -->
                // onClickDelete = viewModel::openDeleteFeed,
                onLongClickFeed = viewModel::openActionsDialog,
                // KMK <--
                onClickManga = { manga ->
                    // KMK -->
                    if (bulkFavoriteState.selectionMode) {
                        bulkFavoriteViewModel.toggleSelection(manga)
                    } else {
                        // KMK <--
                        onMangaClick(navigator, manga)
                    }
                },
                onClickSearch = { onSearchClick(navigator, source, it) },
                searchQuery = state.searchQuery,
                onSearchQueryChange = viewModel::search,
                getMangaState = { viewModel.getManga(initialManga = it) },
                // KMK -->
                navigateUp = { navigator.pop() },
                onWebViewClick = {
                    val httpSource = source as HttpSource
                    // KMK -->
                    // An extension that fails to give its URL would crash the app
                    val url = httpSource.baseUrlOrNull()
                    if (url != null) {
                        // KMK <--
                        navigator.push(
                            WebViewRoute(
                                url = url,
                                initialTitle = httpSource.name,
                                sourceId = httpSource.id,
                            ),
                        )
                    }
                }.takeIf { source is HttpSource },
                onToggleIncognito = viewModel::toggleIncognitoMode,
                onSourceSettingClick = {
                    when {
                        source.isEhBasedSource() && isHentaiEnabled ->
                            navigator.push(SettingsEhScreen)
                        source.anyIs<ConfigurableSource>() ->
                            navigator.push(SourcePreferencesRoute(source.id))
                        else -> {}
                    }
                }.takeIf { isConfigurableSource },
                onSortFeedClick = { showingFeedOrderScreen.value = true }
                    // KNS --> Observe collected state and stop after the first saved search.
                    .takeIf { state.items.any { it is SourceFeedUI.SourceSavedSearch } },
                // KNS <--
                onLongClickManga = { manga ->
                    if (!bulkFavoriteState.selectionMode) {
                        bulkFavoriteViewModel.addRemoveManga(manga, haptic)
                    } else {
                        navigator.push(MangaRoute(manga.id, true))
                    }
                },
                bulkFavoriteViewModel = bulkFavoriteViewModel,
                // KMK <--
            )
        }
    }

    val onDismissRequest = viewModel::dismissDialog
    when (val dialog = state.dialog) {
        is SourceFeedViewModel.Dialog.AddFeed -> {
            SourceFeedAddDialog(
                onDismissRequest = onDismissRequest,
                name = dialog.name,
                addFeed = {
                    viewModel.createFeed(dialog.feedId)
                    onDismissRequest()
                },
            )
        }
        is SourceFeedViewModel.Dialog.DeleteFeed -> {
            SourceFeedDeleteDialog(
                onDismissRequest = onDismissRequest,
                deleteFeed = {
                    viewModel.deleteFeed(dialog.feed)
                    onDismissRequest()
                },
            )
        }
        // KMK -->
        is SourceFeedViewModel.Dialog.FeedActions -> {
            FeedActionsDialog(
                feed = dialog.feedItem.feed,
                title = dialog.feedItem.title,
                onDismissRequest = viewModel::dismissDialog,
                onClickDelete = { viewModel.openDeleteFeed(it) },
            )
        }
        // KMK <--
        is SourceFeedViewModel.Dialog.RenameSavedSearch -> {
            SavedSearchRenameDialog(
                onDismissRequest = onDismissRequest,
                name = dialog.name,
                renameSavedSearch = { name ->
                    viewModel.renameSearch(dialog.id, name) {
                        context.toast(it)
                    }
                },
            )
        }
        is SourceFeedViewModel.Dialog.UpdateSavedSearch -> {
            SavedSearchUpdateDialog(
                onDismissRequest = onDismissRequest,
                updateSavedSearch = {
                    viewModel.updateSearch(dialog.name) {
                        context.toast(it)
                    }
                },
            )
        }
        is SourceFeedViewModel.Dialog.DeleteSavedSearch -> {
            SavedSearchDeleteDialog(
                onDismissRequest = onDismissRequest,
                name = dialog.name,
                deleteSavedSearch = {
                    viewModel.deleteSearch(dialog.id)
                },
            )
        }
        is SourceFeedViewModel.Dialog.Filter -> {
            SourceFilterDialog(
                onDismissRequest = onDismissRequest,
                filters = state.filters,
                // KMK -->
                onReset = viewModel::resetFilters,
                // KMK <--
                onFilter = {
                    viewModel.onFilter { query, filters ->
                        onBrowseClick(
                            navigator = navigator,
                            sourceId = sourceId,
                            search = query,
                            filters = filters,
                        )
                    }
                },
                onUpdate = viewModel::setFilters,
                startExpanded = viewModel.startExpanded,
                onSave = {},
                savedSearches = state.savedSearches,
                onSavedSearch = { search ->
                    viewModel.onSavedSearch(
                        search,
                        onBrowseClick = { query, searchId ->
                            onBrowseClick(
                                navigator = navigator,
                                sourceId = sourceId,
                                search = query,
                                savedSearch = searchId,
                            )
                        },
                        onToast = {
                            context.toast(it)
                        },
                    )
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
                onSavedSearchPressDesc = stringResource(KMR.strings.saved_searches_add_feed),
                shouldShowSavingButton = false,
                // KMK <--
                openMangaDexRandom = if (viewModel.sourceIsMangaDex) {
                    {
                        viewModel.onMangaDexRandom {
                            // KMK -->
                            // navigator.replace(
                            navigator.push(
                                // KMK <--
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
                openMangaDexFollows = if (viewModel.sourceIsMangaDex) {
                    {
                        // KMK -->
                        // navigator.replace(MangaDexFollowsRoute(sourceId))
                        navigator.push(MangaDexFollowsRoute(sourceId))
                        // KMK <--
                    }
                } else {
                    null
                },
            )
        }
        null -> Unit
    }

    // KMK -->
    BulkFavoriteDialogs(
        bulkFavoriteViewModel = bulkFavoriteViewModel,
        dialog = bulkFavoriteState.dialog,
    )
    // KMK <--
}

private fun onMangaClick(navigator: Navigator, manga: Manga) {
    navigator.push(MangaRoute(manga.id, true))
}

private fun onBrowseClick(navigator: Navigator, sourceId: Long, search: String? = null, savedSearch: Long? = null, filters: String? = null) {
    // KMK -->
    // navigator.replace(BrowseSourceRoute(sourceId, search, savedSearch = savedSearch, filtersJson = filters))
    navigator.push(BrowseSourceRoute(sourceId, search, savedSearch = savedSearch, filtersJson = filters))
    // KMK <--
}

private fun onLatestClick(navigator: Navigator, source: Source) {
    // KMK -->
    // navigator.replace(BrowseSourceRoute(source.id, GetRemoteManga.QUERY_LATEST))
    navigator.push(BrowseSourceRoute(source.id, GetRemoteManga.QUERY_LATEST))
    // KMK <--
}

private fun onBrowseClick(navigator: Navigator, source: Source) {
    // KMK -->
    // navigator.replace(BrowseSourceRoute(source.id, GetRemoteManga.QUERY_POPULAR))
    navigator.push(BrowseSourceRoute(source.id, GetRemoteManga.QUERY_POPULAR))
    // KMK <--
}

private fun onSavedSearchClick(navigator: Navigator, source: Source, savedSearch: SavedSearch) {
    // KMK -->
    // navigator.replace(BrowseSourceRoute(source.id, listingQuery = null, savedSearch = savedSearch.id))
    navigator.push(BrowseSourceRoute(source.id, listingQuery = null, savedSearch = savedSearch.id))
    // KMK <--
}

private fun onSearchClick(navigator: Navigator, source: Source, query: String) {
    onBrowseClick(navigator, source.id, query.nullIfBlank())
}
