package eu.kanade.tachiyomi.ui.history

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.result.ResultEffect
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.core.preference.asState
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.history.HistoryScreen
import eu.kanade.presentation.history.components.HistoryDeleteAllDialog
import eu.kanade.presentation.history.components.HistoryDeleteDialog
import eu.kanade.presentation.history.components.HistoryFilterDialog
import eu.kanade.presentation.manga.DuplicateMangaDialog
import eu.kanade.presentation.manga.components.ChapterInfoSheet
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.connections.discord.DiscordRPCService
import eu.kanade.tachiyomi.data.connections.discord.DiscordScreen
import eu.kanade.tachiyomi.ui.base.place.KeepSearchQuery
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.home.TopLevelRoute
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import mihon.app.di.appGraph
import mihon.core.navigation.CategoryRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.feature.migration.dialog.MigrateMangaDialog
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

@Composable
fun HistoryTab() {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val viewModel = metroViewModel<HistoryViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    // KNS -->
    KeepSearchQuery(state.searchQuery, viewModel::updateSearchQuery)
    // KNS <--
    // KMK -->
    val settingsViewModel = metroViewModel<HistorySettingsViewModel>()
    val usePanoramaCover by settingsViewModel.historyPreferences.usePanoramaCover.collectAsState()
    // KMK <--

    HistoryScreen(
        state = state,
        snackbarHostState = snackbarHostState,
        onSearchQueryChange = viewModel::updateSearchQuery,
        onClickCover = { navigator.push(MangaRoute(it)) },
        onClickResume = viewModel::getNextChapterForManga,
        onDialogChange = viewModel::setDialog,
        onClickFavorite = viewModel::addFavorite,
        // KMK -->
        toggleSelectionMode = viewModel::toggleSelectionMode,
        onSelectAll = viewModel::toggleAllSelection,
        onInvertSelection = viewModel::invertSelection,
        onHistorySelected = viewModel::toggleSelection,
        onFilterClicked = viewModel::showFilterDialog,
        hasActiveFilters = state.hasActiveFilters,
        usePanoramaCover = usePanoramaCover,
        // KMK <--
    )

    val onDismissRequest = { viewModel.setDialog(null) }
    when (val dialog = state.dialog) {
        is HistoryViewModel.Dialog.Delete -> {
            HistoryDeleteDialog(
                onDismissRequest = onDismissRequest,
                onDelete = { all ->
                    // KMK -->
                    if (all) {
                        viewModel.removeAllFromHistory(dialog.histories)
                    } else {
                        viewModel.removeFromHistory(dialog.histories)
                    }
                    // KMK <--
                },
            )
        }
        is HistoryViewModel.Dialog.DeleteAll -> {
            HistoryDeleteAllDialog(
                onDismissRequest = onDismissRequest,
                onDelete = viewModel::removeAllHistory,
            )
        }
        is HistoryViewModel.Dialog.DuplicateManga -> {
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
                onMigrate = { viewModel.showMigrateDialog(dialog.manga, it) },
                // KMK -->
                targetManga = dialog.manga,
                // KMK <--
                // KNS -->
                incomingChapterCount = dialog.incomingChapterCount,
                // KNS <--
            )
        }
        is HistoryViewModel.Dialog.ChangeCategory -> {
            ChangeCategoryDialog(
                initialSelection = dialog.initialSelection,
                onDismissRequest = onDismissRequest,
                onEditCategories = { navigator.push(CategoryRoute) },
                onConfirm = { include, _ ->
                    viewModel.moveMangaToCategoriesAndAddToLibrary(dialog.manga, include)
                },
            )
        }
        is HistoryViewModel.Dialog.Migrate -> {
            MigrateMangaDialog(
                current = dialog.current,
                target = dialog.target,
                // Initiated from the context of [dialog.target] so we show [dialog.current].
                onClickTitle = { navigator.push(MangaRoute(dialog.current.id)) },
                onDismissRequest = onDismissRequest,
            )
        }
        // KMK -->
        is HistoryViewModel.Dialog.FilterSheet -> {
            HistoryFilterDialog(
                onDismissRequest = onDismissRequest,
                viewModel = settingsViewModel,
            )
        }
        // KMK <--
        is HistoryViewModel.Dialog.ChapterInfo -> {
            ChapterInfoSheet(
                chapter = dialog.chapter,
                source = dialog.source,
                onDismissRequest = onDismissRequest,
            )
        }
        null -> {}
    }

    // KMK -->
    LaunchedEffect(state.isLoading) {
        if (!state.isLoading) {
            // KMK <--
            (context as? MainActivity)?.ready = true

            // AM (DISCORD) -->
            with(DiscordRPCService) {
                discordScope.launchIO { setScreen(context, DiscordScreen.HISTORY) }
            }
            // <-- AM (DISCORD)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collectLatest { e ->
            when (e) {
                HistoryViewModel.Event.InternalError ->
                    snackbarHostState.showSnackbar(context.stringResource(MR.strings.internal_error))
                HistoryViewModel.Event.HistoryCleared ->
                    snackbarHostState.showSnackbar(context.stringResource(MR.strings.clear_history_completed))
                is HistoryViewModel.Event.OpenChapter -> openChapter(context, snackbarHostState, e.chapter)
            }
        }
    }

    ResultEffect<Unit>(resultKey = TopLevelRoute.History.reselectEventKey) {
        // KNS --> searched past finished manga; the result arrives as an OpenChapter event
        viewModel.continueReading()
        // KNS <--
    }
}

private suspend fun openChapter(context: Context, snackbarHostState: SnackbarHostState, chapter: Chapter?) {
    if (chapter != null) {
        val intent = ReaderActivity.newIntent(context, chapter.mangaId, chapter.id)
        context.startActivity(intent)
    } else {
        snackbarHostState.showSnackbar(context.stringResource(MR.strings.no_next_chapter))
    }
}
