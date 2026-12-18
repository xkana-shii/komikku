package eu.kanade.presentation.more

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.PreviewLightDark
import com.mikepenz.markdown.model.State
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.tachiyomi.ui.more.NewUpdateViewModel
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.UpdateDisabled
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun NewUpdateScreen(
    versionName: String,
    // KUN -->
    releaseNotes: State,
    // KUN <--
    stage: NewUpdateViewModel.Stage,
    downloadProgress: () -> Int,
    onOpenInBrowser: () -> Unit,
    onAcceptUpdate: () -> Unit,
    onRejectUpdate: () -> Unit,
    onSkipUpdate: () -> Unit,
) {
    var showSkipDialog by remember { mutableStateOf(false) }
    if (showSkipDialog) {
        val dismiss = { showSkipDialog = false }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(text = stringResource(MR.strings.update_check_skip_title, versionName)) },
            text = { Text(text = stringResource(MR.strings.update_check_skip_message)) },
            dismissButton = {
                TextButton(onClick = dismiss) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        dismiss()
                        onSkipUpdate()
                    },
                ) {
                    Text(text = stringResource(MR.strings.action_ok))
                }
            },
        )
    }

    // KMK -->
    ReleaseNotesInfoScreen(
        // KMK <--
        headingText = stringResource(MR.strings.update_check_notification_update_available),
        subtitleText = stringResource(SYMR.strings.latest_, versionName),
        acceptText = when (stage) {
            NewUpdateViewModel.Stage.Available -> stringResource(MR.strings.update_check_confirm)
            NewUpdateViewModel.Stage.Downloading -> stringResource(
                MR.strings.downloading_with_progress,
                downloadProgress(),
            )
            NewUpdateViewModel.Stage.Downloaded -> stringResource(MR.strings.action_install)
            NewUpdateViewModel.Stage.Failed -> stringResource(MR.strings.action_retry)
        },
        onAcceptClick = onAcceptUpdate,
        canAccept = stage != NewUpdateViewModel.Stage.Downloading,
        rejectText = stringResource(MR.strings.action_not_now),
        onRejectClick = onRejectUpdate,
        rejectAction = {
            OutlinedButton(onClick = { showSkipDialog = true }) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.UpdateDisabled,
                    contentDescription = stringResource(MR.strings.update_check_skip),
                )
            }
        },
        // KMK -->
        releaseNotes = releaseNotes,
        onOpenInBrowser = onOpenInBrowser,
        // KMK <--
    )
}

@PreviewLightDark
@Composable
private fun NewUpdateScreenPreview() {
    TachiyomiPreviewTheme {
        NewUpdateScreen(
            versionName = "v0.99.9",
            // KMK -->
            releaseNotes = rememberReleaseNotesState(
                """
                ## Yay
                Foobar

                ### More info
                - Hello
                - World
                """,
            ),
            // KMK <--
            stage = NewUpdateViewModel.Stage.Available,
            downloadProgress = { 0 },
            onOpenInBrowser = {},
            onAcceptUpdate = {},
            onRejectUpdate = {},
            onSkipUpdate = {},
        )
    }
}
