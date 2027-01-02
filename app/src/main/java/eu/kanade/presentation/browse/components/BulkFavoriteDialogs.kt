package eu.kanade.presentation.browse.components

import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.manga.DuplicateMangaDialog
import eu.kanade.tachiyomi.ui.browse.BulkFavoriteViewModel
import eu.kanade.tachiyomi.ui.browse.BulkFavoriteViewModel.Dialog
import mihon.core.navigation.CategoryRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.core.navigation.Navigator
import mihon.feature.migration.dialog.MigrateMangaDialog
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Checklist
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Compose to shows the bulk favorite dialogs.
 *
 * @param bulkFavoriteViewModel the screen model.
 * @param dialog the dialog to show.
 */
@Composable
fun BulkFavoriteDialogs(
    bulkFavoriteViewModel: BulkFavoriteViewModel,
    dialog: Dialog?,
) {
    val navigator = LocalNavigator.current
    val bulkFavoriteState by bulkFavoriteViewModel.state.collectAsState()

    when (dialog) {
        /* Bulk-favorite actions */
        is Dialog.ChangeMangasCategory ->
            ChangeMangasCategoryDialog(
                dialog = dialog,
                navigator = navigator,
                onDismiss = bulkFavoriteViewModel::dismissDialog,
                onConfirm = { include, exclude ->
                    bulkFavoriteViewModel.setMangasCategories(dialog.mangas, include, exclude)
                },
            )

        is Dialog.BulkAllowDuplicate ->
            BulkAllowDuplicateDialog(
                dialog = dialog,
                navigator = navigator,
                onDismiss = bulkFavoriteViewModel::dismissDialog,
                stopRunning = bulkFavoriteViewModel::stopRunning,
                addFavorite = bulkFavoriteViewModel::addFavorite,
                showMigrateDialog = bulkFavoriteViewModel::showMigrateDialog,
                addFavoriteDuplicate = bulkFavoriteViewModel::addFavoriteDuplicate,
                removeDuplicateSelectedManga = bulkFavoriteViewModel::removeDuplicateSelectedManga,
                // KUN -->
                removeDuplicateFromLibrary = bulkFavoriteViewModel::removeDuplicateFromLibrary,
                // KUN <--
            )

        /* Single-favorite actions for screens originally don't have it */
        is Dialog.AddDuplicateManga ->
            AddDuplicateMangaDialog(
                dialog = dialog,
                navigator = navigator,
                onDismiss = bulkFavoriteViewModel::dismissDialog,
                stopRunning = bulkFavoriteViewModel::stopRunning,
                toggleSelectionMode = bulkFavoriteViewModel::toggleSelectionMode,
                addFavorite = bulkFavoriteViewModel::addFavorite,
                showMigrateDialog = bulkFavoriteViewModel::showMigrateDialog,
                // KUN -->
                removeDuplicateFromLibrary = bulkFavoriteViewModel::removeDuplicateFromLibrary,
                // KUN <--
            )

        is Dialog.RemoveManga ->
            RemoveMangaDialog(
                dialog = dialog,
                onDismiss = bulkFavoriteViewModel::dismissDialog,
                changeMangaFavorite = bulkFavoriteViewModel::changeMangaFavorite,
            )

        is Dialog.Migrate ->
            ShowMigrateDialog(
                dialog = dialog,
                navigator = navigator,
                state = bulkFavoriteState,
                onDismiss = bulkFavoriteViewModel::dismissDialog,
                stopRunning = bulkFavoriteViewModel::stopRunning,
                toggleSelection = bulkFavoriteViewModel::toggleSelection,
                addFavorite = bulkFavoriteViewModel::addFavorite,
            )

        else -> {}
    }
}

@Composable
private fun ShowMigrateDialog(
    dialog: Dialog.Migrate,
    navigator: Navigator?,
    state: BulkFavoriteViewModel.State,
    onDismiss: () -> Unit,
    stopRunning: () -> Unit,
    toggleSelection: (Manga, toSelectedState: Boolean) -> Unit,
    addFavorite: () -> Unit,
) {
    // KUN -->
    LaunchedEffect(Unit) {
        stopRunning()
    }
    // KUN <--

    MigrateMangaDialog(
        current = dialog.current,
        target = dialog.target,
        // Initiated from the context of [dialog.target] so we show [dialog.current].
        onClickTitle = { navigator?.push(MangaRoute(dialog.current.id)) },
        onDismissRequest = onDismiss,
        onComplete = {
            toggleSelection(dialog.target, false)
            onDismiss()
            // `selection.size` is at current value before calling above `toggleSelection`
            if (state.selection.size > 1) {
                // Continue adding favorites
                addFavorite()
            }
        },
    )
}

/**
 * Shows dialog to add a single manga to library when there are duplicates.
 */
@Composable
private fun AddDuplicateMangaDialog(
    dialog: Dialog.AddDuplicateManga,
    navigator: Navigator?,
    onDismiss: () -> Unit,
    stopRunning: () -> Unit,
    toggleSelectionMode: (Boolean) -> Unit,
    addFavorite: (Manga) -> Unit,
    showMigrateDialog: (manga: Manga, duplicate: Manga) -> Unit,
    // KUN -->
    removeDuplicateFromLibrary: (Manga) -> Unit,
    // KUN <--
) {
    // KUN -->
    LaunchedEffect(Unit) {
        stopRunning()
    }
    // KUN <--

    DuplicateMangaDialog(
        manga = dialog.manga,
        duplicates = dialog.duplicates,
        onDismissRequest = onDismiss,
        onConfirm = {
            toggleSelectionMode(false)
            addFavorite(dialog.manga)
        },
        // KUN -->
        onOpenManga = {
            stopRunning()
            onDismiss()
            navigator?.push(MangaRoute(it.id))
        },
        // KUN <--
        onMigrate = { showMigrateDialog(dialog.manga, it) },
        targetManga = dialog.manga,
        // KNS -->
        incomingChapterCount = dialog.incomingChapterCount,
        // KNS <--
    )
}

@Composable
private fun RemoveMangaDialog(
    dialog: Dialog.RemoveManga,
    onDismiss: () -> Unit,
    changeMangaFavorite: (Manga) -> Unit,
) {
    RemoveMangaDialog(
        onDismissRequest = onDismiss,
        onConfirm = { changeMangaFavorite(dialog.manga) },
        mangaToRemove = dialog.manga,
    )
}

@Composable
private fun ChangeMangasCategoryDialog(
    dialog: Dialog.ChangeMangasCategory,
    navigator: Navigator?,
    onDismiss: () -> Unit,
    onConfirm: (List<Long>, List<Long>) -> Unit,
) {
    ChangeCategoryDialog(
        initialSelection = dialog.initialSelection,
        onDismissRequest = onDismiss,
        onEditCategories = { navigator?.push(CategoryRoute) },
        onConfirm = onConfirm,
    )
}

/**
 * Shows dialog to bulk allow/skip or migrate multiple manga to library when there are duplicates.
 */
@Composable
private fun BulkAllowDuplicateDialog(
    dialog: Dialog.BulkAllowDuplicate,
    navigator: Navigator?,
    onDismiss: () -> Unit,
    stopRunning: () -> Unit,
    addFavorite: (startIdx: Int) -> Unit,
    showMigrateDialog: (manga: Manga, duplicate: Manga) -> Unit,
    addFavoriteDuplicate: (skipAllDuplicates: Boolean) -> Unit,
    removeDuplicateSelectedManga: (index: Int) -> Unit,
    // KUN -->
    removeDuplicateFromLibrary: (Manga) -> Unit,
    // KUN <--
) {
    DuplicateMangaDialog(
        manga = dialog.manga,
        duplicates = dialog.duplicates,
        onDismissRequest = onDismiss,
        onConfirm = { addFavorite(dialog.currentIdx + 1) },
        // KUN -->
        onOpenManga = {
            stopRunning()
            onDismiss()
            navigator?.push(MangaRoute(it.id))
        },
        // KUN <--
        onMigrate = { showMigrateDialog(dialog.manga, it) },
        targetManga = dialog.manga,
        // KNS -->
        incomingChapterCount = dialog.incomingChapterCount,
        // KNS <--
        bulkFavoriteManga = dialog.manga,
        onAllowAllDuplicate = { addFavoriteDuplicate(false) },
        onSkipAllDuplicate = { addFavoriteDuplicate(true) },
        onSkipDuplicate = {
            removeDuplicateSelectedManga(dialog.currentIdx)
            addFavorite(dialog.currentIdx)
        },
        stopRunning = stopRunning,
    )
}

@Composable
fun bulkSelectionButton(
    isRunning: Boolean,
    toggleSelectionMode: () -> Unit,
): AppBar.AppBarAction {
    val title = stringResource(KMR.strings.action_bulk_select)
    return if (isRunning) {
        AppBar.ActionCompose(
            title = title,
        ) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(24.dp),
                strokeWidth = 2.dp,
            )
        }
    } else {
        AppBar.Action(
            title = title,
            icon = MaterialSymbols.Rounded.Checklist,
            onClick = toggleSelectionMode,
        )
    }
}
