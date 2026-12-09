package exh.ui.metadata

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.source.online.MetadataSource
import exh.metadata.metadata.RaisedSearchMetadata
import exh.metadata.metadata.raiseMetadata
import exh.metadata.metadata.syMetadata
import exh.source.getMainSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

@AssistedInject
class MetadataViewViewModel(
    @Assisted val mangaId: Long,
    @Assisted val sourceId: Long,
    private val sourceManager: SourceManager,
    private val getManga: GetManga,
    private val uiPreferences: UiPreferences,
) : ViewModel() {

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(mangaId: Long, sourceId: Long): MetadataViewViewModel
    }

    val state: StateFlow<MetadataViewState>
        field = MutableStateFlow<MetadataViewState>(MetadataViewState.Loading)

    // KMK -->
    val themeCoverBased = uiPreferences.themeCoverBased.get()
    // KMK <--

    private val _manga = MutableStateFlow<Manga?>(null)
    val manga = _manga.asStateFlow()

    init {
        viewModelScope.launchIO {
            val manga = getManga.await(mangaId)
            _manga.value = manga

            val metadataSource = sourceManager.get(sourceId)?.getMainSource<MetadataSource<*, *>>()
            if (metadataSource == null) {
                state.value = MetadataViewState.SourceNotFound
                return@launchIO
            }

            state.value = when (val meta = manga?.memo?.syMetadata()?.raiseMetadata(metadataSource.metaClass)) {
                null -> MetadataViewState.MetadataNotFound
                else -> MetadataViewState.Success(meta)
            }
        }
    }
}

sealed class MetadataViewState {
    data object Loading : MetadataViewState()
    data class Success(val meta: RaisedSearchMetadata) : MetadataViewState()
    data object MetadataNotFound : MetadataViewState()
    data object SourceNotFound : MetadataViewState()
}
