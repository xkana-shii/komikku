package eu.kanade.tachiyomi.ui.more

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.presentation.more.ComingUpdatesScreen
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.updater.AppUpdateDownloadJob
import eu.kanade.tachiyomi.data.updater.previewPackageName
import eu.kanade.tachiyomi.util.system.openInBrowser
import mihon.core.navigation.LocalNavigator

@Composable
fun ComingUpdatesScreen(
    versionName: String,
    changelogInfo: String,
    releaseLink: String,
    downloadLink: String,
    // KUN -->
    digest: String? = null,
    // KUN <--
) {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val viewModel = assistedMetroViewModel<ReleaseNotesViewModel, ReleaseNotesViewModel.Factory> {
        create(changelogInfo)
    }
    val releaseNotes by viewModel.state.collectAsState()

    ComingUpdatesScreen(
        versionName = versionName,
        releaseNotes = releaseNotes,
        onOpenInBrowser = { context.openInBrowser(releaseLink) },
        onRejectUpdate = navigator::pop,
        onAcceptUpdate = {
            AppUpdateDownloadJob.start(
                context = context,
                url = downloadLink,
                title = versionName,
                // KUN -->
                digest = digest,
                // KUN <--
                // KNS --> Preview APKs install beside stable builds under the .beta package ID.
                expectedPackageName = previewPackageName(BuildConfig.APPLICATION_ID),
                // KNS <--
            )
            navigator.pop()
        },
    )
}
