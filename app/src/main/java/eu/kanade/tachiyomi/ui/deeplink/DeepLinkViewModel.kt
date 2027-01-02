package eu.kanade.tachiyomi.ui.deeplink

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.source.ResolvableSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.UriType
import eu.kanade.tachiyomi.util.system.toast
import exh.log.xLogE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import mihon.domain.manga.model.toDomainManga
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.domain.chapter.interactor.GetChapterByUrlAndMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import eu.kanade.tachiyomi.source.online.ResolvableSource as LegacyResolvableSource

@AssistedInject
class DeepLinkViewModel(
    @Assisted query: String,
    private val sourceManager: SourceManager,
    private val networkToLocalManga: NetworkToLocalManga,
    private val getChapterByUrlAndMangaId: GetChapterByUrlAndMangaId,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
) : ViewModel() {

    val state: StateFlow<DeepLinkViewModel.State>
        field = MutableStateFlow<DeepLinkViewModel.State>(State.Loading)

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(query: String): DeepLinkViewModel
    }

    // KMK -->
    // The extension resolves the link, usually over the network. A failure there (offline, a page that changed, an
    // Error such as TODO()) would crash the app from this coroutine, so it falls back to a global search for the link,
    // as for a link no source recognizes.
    private val resolveFailed = CoroutineExceptionHandler { _, e ->
        xLogE("Failed to resolve a deep link", e)
        state.update { State.NoResults }
    }
    // KMK <--

    init {
        // KMK -->
        // Kept for the check when the resolve ends: once the screen closes, its scope is cancelled, and reading
        // viewModelScope again could look active
        val scope = viewModelScope
        val resolve = (scope + resolveFailed).launch(Dispatchers.IO) {
            // KMK <--
            val sources = sourceManager.getAll()
            val source = sources
                .firstOrNull { it is ResolvableSource && it.isResolvable(query) }
            if (source != null) {
                val resource = (source as ResolvableSource).resolve(query)
                if (resource !is ResolvableSource.Resource.Manga) {
                    state.update { State.NoResults }
                    return@launch
                }

                val manga = networkToLocalManga(resource.manga.toDomainManga(source.id))
                // KMK -->
                // The title already resolved and is saved, so a failure finding the chapter opens the title, with the
                // error in a toast, instead of falling back to a global search through resolveFailed
                val chapter = try {
                    // KMK <--
                    resource.chapter?.let { getChapterFromSChapter(it, manga, source) }
                    // KMK -->
                } catch (e: Throwable) {
                    // Rethrows only this coroutine's own cancellation: a CancellationException from the extension (its
                    // own timeout) is a failure like any other
                    ensureActive()
                    showChapterFailure(e)
                    null
                }
                // KMK <--
                state.update { State.Result(manga, chapter?.id) }
                return@launch
            }

            // KUN -->
            // Extensions built against extensions-lib 1.5 still implement the online
            // getUriType/getManga/getChapter API; keep resolving through it.
            val legacySource = sources.filterIsInstance<LegacyResolvableSource>()
                .firstOrNull { it.getUriType(query) != UriType.Unknown }

            val manga = legacySource?.getManga(query)?.let {
                networkToLocalManga(it.toDomainManga(legacySource.id))
            }

            // KMK -->
            // The title already resolved and is saved, so a failure finding the chapter opens the title, with the error
            // in a toast, instead of falling back to a global search through resolveFailed
            val chapter = if (legacySource != null && manga != null) {
                try {
                    if (legacySource.getUriType(query) == UriType.Chapter) {
                        legacySource.getChapter(query)?.let { getChapterFromSChapter(it, manga, legacySource) }
                    } else {
                        null
                    }
                } catch (e: Throwable) {
                    ensureActive()
                    showChapterFailure(e)
                    null
                }
            } else {
                null
            }
            // KMK <--
            // KUN <--

            state.update {
                if (manga == null) {
                    State.NoResults
                } else {
                    State.Result(manga, chapter?.id)
                }
            }
            // KUN <--
        }

        // KMK -->
        // A CancellationException the extension throws itself (its own timeout) ends the resolve as cancelled, which
        // skips resolveFailed and left the screen loading: fall back to the global search for it too
        resolve.invokeOnCompletion { cause ->
            if (cause is CancellationException && scope.isActive) {
                xLogE("Failed to resolve a deep link", cause)
                state.update { if (it == State.Loading) State.NoResults else it }
            }
        }
        // KMK <--
    }

    private suspend fun showChapterFailure(e: Throwable) {
        this.xLogE("Failed to resolve the chapter of a deep link", e)
        val context = Injekt.get<Application>()
        // NoChaptersException, from an empty chapter list, has no message of its own
        val message = if (e is NoChaptersException) {
            context.stringResource(MR.strings.no_chapters_error)
        } else {
            with(context) { e.formattedMessage }
        }
        withUIContext { context.toast(message) }
    }

    private suspend fun getChapterFromSChapter(sChapter: SChapter, manga: Manga, source: Source): Chapter? {
        val localChapter = getChapterByUrlAndMangaId.await(sChapter.url, manga.id)

        if (localChapter != null) return localChapter
        // KMK -->
        // Thrown to the catch in init, which shows the error in a toast and opens the title: the title screen
        // only fetches the chapters again, and shows its own error, when the library has none of them
        updateMangaFromRemote(manga = manga, updateChapters = true).getOrThrow()
        // KMK <--
        return getChapterByUrlAndMangaId.await(sChapter.url, manga.id)
    }

    sealed interface State {
        @Immutable
        data object Loading : State

        @Immutable
        data object NoResults : State

        @Immutable
        data class Result(val manga: Manga, val chapterId: Long? = null) : State
    }
}
