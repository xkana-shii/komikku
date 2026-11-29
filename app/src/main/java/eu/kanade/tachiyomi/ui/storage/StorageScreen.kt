package eu.kanade.tachiyomi.ui.storage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.storage.StorageScreenContent
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen

// KNS -->
@Composable
fun StorageScreen() {
        val navigator = LocalNavigator.current
        val viewModel = metroViewModel<StorageViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(KMR.strings.storage_overview),
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { paddingValues ->
            when (val current = state) {
                is StorageViewModel.State.Loading -> LoadingScreen(
                    percentage = current.progress,
                    message = KMR.strings.storage_overview_calculating,
                )
                is StorageViewModel.State.Success -> StorageScreenContent(
                    state = current,
                    paddingValues = paddingValues,
                    onCategorySelected = viewModel::selectCategory,
                    onDelete = viewModel::delete,
                    onClickCover = { navigator.push(MangaRoute(it.entry.manga.id)) },
                )
            }
        }
}
// KNS <--
