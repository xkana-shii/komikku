package eu.kanade.tachiyomi.ui.more

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.presentation.more.WhatsNewScreen
import eu.kanade.tachiyomi.util.system.openInBrowser
import mihon.core.navigation.LocalNavigator

@Composable
fun WhatsNewScreen(
    currentVersion: String,
    versionName: String,
    changelogInfo: String,
    releaseLink: String,
) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val viewModel = assistedMetroViewModel<ReleaseNotesViewModel, ReleaseNotesViewModel.Factory> {
        create(changelogInfo)
    }
    val releaseNotes by viewModel.state.collectAsState()

    WhatsNewScreen(
        currentVersion = currentVersion,
        versionName = versionName,
        releaseNotes = releaseNotes,
        onOpenInBrowser = { context.openInBrowser(releaseLink) },
        onAcceptUpdate = { navigator.pop() },
    )
}
