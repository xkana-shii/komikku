package exh.ui.smartsearch

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.source.SmartSearchConfig
import eu.kanade.tachiyomi.ui.browse.source.SourcesScreen
import exh.log.xLogE
import komikun.titlefilter.TitleFilterPreferences
import komikun.titlefilter.TitleFilterSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import mihon.feature.migration.list.search.SmartSourceSearchEngine
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

@AssistedInject
class SmartSearchViewModel(
    @Assisted sourceId: Long,
    @Assisted private val config: SmartSearchConfig,
    private val networkToLocalManga: NetworkToLocalManga,
    private val sourceManager: SourceManager,
    // KUN -->
    private val titleFilterPreferences: TitleFilterPreferences,
    // KUN <--
) : ViewModel() {

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(sourceId: Long, config: SmartSearchConfig): SmartSearchViewModel
    }

    val state: StateFlow<SmartSearchViewModel.SearchResults?>
        field = MutableStateFlow<SmartSearchViewModel.SearchResults?>(null)
    // KUN -->
    /** The visible search title: filtered once with the origin entry source's override. */
    val searchTitle: String = TitleFilterSearch.filterSourceQuery(
        query = config.origTitle,
        sourceId = config.origSourceId,
        titleDerived = true,
        preferences = titleFilterPreferences,
    ) ?: config.origTitle

    private val smartSearchEngine = SmartSourceSearchEngine(
        null,
        titleFilter = { _, _ -> searchTitle },
    )
    // KUN <--

    /** Null until the source has been resolved. */
    val source: StateFlow<Source?>
        field = MutableStateFlow<Source?>(null)

    init {
        viewModelScope.launchIO {
            val source = sourceManager.getOrStub(sourceId)
            this@SmartSearchViewModel.source.value = source

            val result = try {
                val resultManga = smartSearchEngine.deepSearch(source, config.origTitle)
                if (resultManga != null) {
                    val localManga = networkToLocalManga(resultManga)
                    SearchResults.Found(localManga)
                } else {
                    SearchResults.NotFound
                }
                // KMK -->
                // Throwable, not Exception: an Error from the extension's search (TODO(), a class missing from the app)
                // would crash the app
            } catch (e: Throwable) {
                // KMK <--
                if (e is CancellationException) {
                    throw e
                } else {
                    // KMK -->
                    // Only a generic error is shown, so log an Error's stack trace
                    if (e is Error) {
                        this@SmartSearchViewModel.xLogE(
                            "Smart search failed in ${source.name} (${source.lang}, ${source.id})",
                            e,
                        )
                    }
                    // KMK <--
                    SearchResults.Error
                }
            }

            state.value = result
        }
    }

    sealed class SearchResults {
        data class Found(val manga: Manga) : SearchResults()
        data object NotFound : SearchResults()
        data object Error : SearchResults()
    }
}
