package eu.kanade.tachiyomi.ui.more

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.parseMarkdownFlow
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor

/**
 * Parses release notes (which can hold many releases) off the main thread.
 *
 * Kept in a view model so the parsed notes survive the activity being recreated (like on
 * rotation): the list then has all its items on the first frame and gets its scroll position back.
 */
@AssistedInject
class ReleaseNotesViewModel(
    @Assisted changelogInfo: String,
) : ViewModel() {

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(changelogInfo: String): ReleaseNotesViewModel
    }

    val state: StateFlow<State> = flow {
        emitAll(
            parseMarkdownFlow(
                content = changelogInfo.trimIndent(),
                flavour = GFMFlavourDescriptor(),
            ),
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, State.Loading())
}
