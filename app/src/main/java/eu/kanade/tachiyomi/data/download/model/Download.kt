package eu.kanade.tachiyomi.data.download.model

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Duration.Companion.milliseconds

data class Download(
    val source: HttpSource,
    val manga: Manga,
    val chapter: Chapter,
) {
    @Transient
    private val _pagesFlow = MutableStateFlow<List<Page>?>(null)

    @Transient
    val pagesFlow = _pagesFlow.asStateFlow()
    var pages: List<Page>?
        get() = _pagesFlow.value
        set(pages) {
            _pagesFlow.value = pages
        }

    val downloadedImages: Int
        get() = pages?.count { it.status == Page.State.Ready } ?: 0

    // KUN -->
    /**
     * True while every page is on disk and only post-processing remains (ComicInfo, the archive step,
     * the OCR bake). Set around the bake and cleared in a `finally`, so it is false on every exit; the
     * stop path sends such a chapter back to `QUEUE` (never `ERROR`) and the notifier shows it as
     * indeterminate.
     */
    @Transient
    @Volatile
    var postProcessing: Boolean = false

    /**
     * The order this download was persisted with by [DownloadStore][eu.kanade.tachiyomi.data.download.DownloadStore]
     * (`addAll`/`restore`). Restored entries keep the previous process's order, so merging them into
     * the live queue sorts by this instead of blindly appending, keeping live and persisted order
     * identical after a concurrent `queueChapters`. [Int.MAX_VALUE] when unknown (stable sort puts
     * it at the end).
     */
    @Transient
    @Volatile
    internal var persistedOrder: Int = Int.MAX_VALUE
    // KUN <--

    @Transient
    private val _statusFlow = MutableStateFlow(State.NOT_DOWNLOADED)

    @Transient
    val statusFlow = _statusFlow.asStateFlow()
    var status: State
        get() = _statusFlow.value
        set(status) {
            _statusFlow.value = status
        }

    @Transient
    val progressFlow = _pagesFlow
        .flatMapLatest { pages ->
            if (pages == null) {
                flowOf(0)
            } else {
                combine(pages.map(Page::progressFlow)) { it.average().toInt() }
            }
        }
        .distinctUntilChanged()
        .debounce(50.milliseconds)

    val progress: Int
        get() {
            val pages = pages ?: return 0
            return pages.map(Page::progress).average().toInt()
        }

    enum class State(val value: Int) {
        NOT_DOWNLOADED(0),
        QUEUE(1),
        DOWNLOADING(2),
        DOWNLOADED(3),
        ERROR(4),
    }
}
