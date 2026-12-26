package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.viewmodel.CreationExtras
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.browse.GlobalSearchScreen
import eu.kanade.presentation.browse.components.BulkFavoriteDialogs
import eu.kanade.tachiyomi.ui.base.place.rememberSavedPlace
import eu.kanade.tachiyomi.ui.browse.BulkFavoriteViewModel
import mihon.core.navigation.BrowseSourceRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import tachiyomi.presentation.core.screens.LoadingScreen

@Composable
fun GlobalSearchScreen(
    searchQuery: String,
    extensionFilter: String?,
    // SY -->
    categoryId: Long? = null,
    // SY <--
    // KUN -->
    titleDerived: Boolean = false,
    titleFilterSourceId: Long? = null,
    // KUN <--
) {
    val navigator = LocalNavigator.current

    // KNS -->
    val place = rememberSavedPlace(SearchPlace.serializer())
    // KNS <--
    val viewModel =
        assistedMetroViewModel<GlobalSearchViewModel, GlobalSearchViewModel.Factory> {
            // SY -->
            create(
                initialQuery = searchQuery,
                initialExtensionFilter = extensionFilter,
                initialCategoryId = categoryId,
                // KUN -->
                titleDerived = titleDerived,
                titleFilterSourceId = titleFilterSourceId,
                // KUN <--
                // KNS -->
                restoredPlace = place.restored,
                // KNS <--
            )
            // SY <--
        }
    // KNS -->
    SideEffect { place.capture = viewModel::currentPlace }
    // KNS <--
    val state by viewModel.state.collectAsState()
    var showSingleLoadingScreen by remember {
        mutableStateOf(searchQuery.isNotEmpty() && !extensionFilter.isNullOrEmpty() && state.total == 1)
    }

    // KMK -->
    val bulkFavoriteViewModel = metroViewModel<BulkFavoriteViewModel>()
    val bulkFavoriteState by bulkFavoriteViewModel.state.collectAsState()

    val haptic = LocalHapticFeedback.current

    BackHandler(enabled = bulkFavoriteState.selectionMode) {
        bulkFavoriteViewModel.backHandler()
    }
    // KMK <--

    if (showSingleLoadingScreen) {
        LoadingScreen()

        LaunchedEffect(state.items) {
            when (val result = state.items.values.singleOrNull()) {
                SearchItemResult.Loading -> return@LaunchedEffect
                is SearchItemResult.Success -> {
                    val manga = result.result.singleOrNull()
                    if (manga != null) {
                        navigator.replace(MangaRoute(manga.id, true))
                    } else {
                        // Backoff to result screen
                        showSingleLoadingScreen = false
                    }
                }
                else -> showSingleLoadingScreen = false
            }
        }
    } else {
        GlobalSearchScreen(
            state = state,
            navigateUp = navigator::pop,
            onChangeSearchQuery = viewModel::updateSearchQuery,
            onSearch = { viewModel.search() },
            getManga = { viewModel.getManga(it) },
            onChangeSearchFilter = viewModel::setSourceFilter,
            onToggleResults = viewModel::toggleFilterResults,
            onClickSource = {
                // KUN -->
                navigator.push(
                    BrowseSourceRoute(it.id, state.searchQuery),
                )
                // KUN <--
            },
            // KMK -->
            onClickItem = { manga ->
                if (bulkFavoriteState.selectionMode) {
                    bulkFavoriteViewModel.toggleSelection(manga)
                } else {
                    navigator.push(MangaRoute(manga.id, true))
                }
            },
            onLongClickItem = { manga ->
                if (!bulkFavoriteState.selectionMode) {
                    bulkFavoriteViewModel.addRemoveManga(manga, haptic)
                } else {
                    navigator.push(MangaRoute(manga.id, true))
                }
            },
            bulkFavoriteViewModel = bulkFavoriteViewModel,
            hasPinnedSources = produceState(initialValue = false) { value = viewModel.hasPinnedSources() }.value,
            // KMK <--
            // SY -->
            onCategoryFilterChange = viewModel::setCategoryFilter,
            // SY <--
        )
    }

    // KMK -->
    BulkFavoriteDialogs(
        bulkFavoriteViewModel = bulkFavoriteViewModel,
        dialog = bulkFavoriteState.dialog,
    )
    // KMK <--
}
