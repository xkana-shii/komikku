package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import exh.source.isEhBasedSource
import exh.util.DataSaver
import exh.util.DataSaver.Companion.getImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import mihon.data.cache.ChapterCache
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

/**
 * Loader used to load chapters from an online source.
 */
internal class HttpPageLoader(
    private val chapter: ReaderChapter,
    private val source: HttpSource,
    private val chapterCache: ChapterCache,
    private val appScope: CoroutineScope,
    private val canLoadAhead: () -> Boolean,
    private val isBeingRead: () -> Boolean,
    // SY -->
    private val readerPreferences: ReaderPreferences,
    sourcePreferences: SourcePreferences,
    // SY <--
) : PageLoader() {

    // EXH -->
    // KUN -->
    // The EXH reader thread count bounds how many pages the parallel loader downloads at once,
    // replacing the old queue of worker coroutines with a semaphore.
    private val readerThreads = readerPreferences.readerThreads.get().coerceAtLeast(1)
    private val downloadSemaphore = Semaphore(readerThreads)
    // KUN <--
    // EXH <--

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // SY -->
    private val preloadSize = readerPreferences.preloadSize.get()

    private val dataSaver = DataSaver(source, sourcePreferences)
    // SY <--

    private val chunkProcessLock = Any()
    private var chunkProcessJob: Job? = null
    private val downloadJobs = ConcurrentHashMap<Int, Job>()

    /** The page being read, which downloads are planned around. */
    @Volatile
    private var selectedIndex = -1

    override var isLocal: Boolean = false

    /**
     * Returns the page list for a chapter. It tries to return the page list from the local cache,
     * otherwise fallbacks to network.
     */
    override suspend fun getPages(): List<ReaderPage> {
        val pages = chapterCache.getPageList(chapter.chapter)
            ?: source.getPageList(chapter.chapter.toSChapter())
        // SY -->
        return pages.mapIndexed { index, page ->
            // Don't trust sources and use our own indexing
            ReaderPage(index, page.url, page.imageUrl, page.musicKey)
        }
            .also {
                // Nothing loads ahead until the chapter is read, so a preloaded one only loads what the viewer asks
                // for, near where it's being read
                selectedIndex = minOf(chapter.requestedPage, it.lastIndex)
            }
        // SY <--
    }

    /**
     * Loads a page through the rolling chunk schedule. Handles re-enqueueing pages if they were evicted
     * from the cache.
     */
    override suspend fun loadPage(page: ReaderPage) {
        withContext(Dispatchers.IO) {
            requeueIfNeeded(page)
            // Others wait for the selected page rather than for the chain, which reaches pages before it last, and
            // without load ahead only those near it
            downloadJobs[selectedIndex]?.join()
            launchLoadOnce(page)
        }
    }

    override fun onPageSelected(page: ReaderPage) {
        selectedIndex = page.index
        scope.launch {
            requeueIfNeeded(page)
            synchronized(chunkProcessLock) {
                // A newer selection plans instead, else this one would cancel its downloads
                if (page.index != selectedIndex) return@launch
                // Planning the chunks walks the whole chapter, so don't make the page being read wait on it
                launchLoadOnce(page)
                // Alone in the first chunk, so it has the connection to itself and shows sooner
                // KUN -->
                // A flat chunk size: the reader thread semaphore already bounds how many downloads run at once.
                chapter.pages.orEmpty().loadByRollingChunked(page.index, 1, 5) { chunks ->
                    // KUN <--
                    val continueLoading = chunks.take(3).flatten().map { it.index }.toSet()
                    // Not removed: a cancelled download keeps its page's status until it ends, so a new one queues
                    // behind it
                    downloadJobs.filterKeys { it !in continueLoading }.values.forEach { it.cancel() }
                }
            }
        }
    }

    /**
     * Puts [page] back in the queue if it failed or its image was evicted from the cache.
     */
    private suspend fun requeueIfNeeded(page: ReaderPage) {
        val imageUrl = page.imageUrl

        // Check if the image has been deleted
        if (page.status == Page.State.Ready && imageUrl != null && !chapterCache.isImageInCache(imageUrl)) {
            page.status = Page.State.Queue
        }

        // Automatically retry failed pages when subscribed to this page
        if (page.status is Page.State.Error) {
            page.status = Page.State.Queue
        }
    }

    /**
     * Retries a page. This method is only called from user interaction on the viewer.
     */
    override fun retryPage(page: ReaderPage) {
        if (page.status is Page.State.Error) {
            page.status = Page.State.Queue
        }
        // EXH -->
        // Grab a new image URL on EXH sources
        if (source.isEhBasedSource()) {
            page.imageUrl = null
        }
        // EXH <--

        // KUN -->
        // A page whose download succeeded but whose image failed to decode is still Ready, with the
        // broken image cached. Queue it so a retry is picked up: boostPage only acts on a queued page
        // and launchLoadOnce only launches a queued or errored one with no job in flight. The loads
        // below are forced, so they re-fetch the image instead of reusing the cached copy.
        if (retryNeedsQueue(page.status)) {
            page.status = Page.State.Queue
        }
        if (readerPreferences.readerInstantRetry.get()) {
            // Load the page right away, bypassing the rolling chunk schedule
            boostPage(page)
        } else {
            // Retry through the normal schedule so the surrounding pages load too. Force the failed
            // page so a cached-but-undecodable image is fetched again.
            page.chapter.pages.orEmpty().loadByRollingChunked(page.index, 3, 5, force = true)
        }
        // KUN <--
    }

    override fun recycle() {
        super.recycle()
        scope.cancel()
        downloadJobs.clear()

        // Cache current page list progress for online chapters to allow a faster reopen
        chapter.pages?.let { pages ->
            appScope.launch(Dispatchers.IO) {
                try {
                    // Convert to pages without reader information
                    val pagesToSave = pages.map { Page(it.index, it.url, it.imageUrl, it.musicKey) }
                    chapterCache.putPageList(chapter.chapter, pagesToSave)
                } catch (e: Throwable) {
                    if (e is CancellationException) {
                        throw e
                    }
                }
            }
        }
    }

    /**
     * Keeps [this] in [downloadJobs] under [pageIndex] until it completes. The entry is only removed if it still
     * points at this job, so a newer job for the same page isn't evicted by an older one finishing.
     */
    private fun Job.trackAsDownloadJob(pageIndex: Int) = also { job ->
        downloadJobs[pageIndex] = job
        job.invokeOnCompletion { downloadJobs.remove(pageIndex, job) }
    }

    /**
     * Starts loading [page] unless it's already loaded or a load is already in flight for it. Claiming the slot and
     * starting the job has to be atomic, otherwise two chunk chains can both launch the same page.
     */
    private fun launchLoadOnce(page: ReaderPage, /* KUN --> */ force: Boolean = false /* KUN <-- */): Job? {
        val pageIndex = page.index
        // A page another chain is already loading still counts towards this chunk, otherwise the chain moves on
        // and starts the next chunk while it's in flight. Not isActive, which is also false before a claimed job
        // starts.
        val previous = downloadJobs[pageIndex]
        if (previous != null && !previous.isCancelled && !previous.isCompleted) return previous
        if (previous == null && page.status !is Page.State.Queue && page.status !is Page.State.Error) return null

        // KUN -->
        // A cancelled download only puts its page back in the queue once it ends
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            if (page.status is Page.State.Queue || page.status is Page.State.Error) internalLoadPage(page, force)
        }
        // KUN <--
        val claimed = if (previous == null) {
            downloadJobs.putIfAbsent(pageIndex, job) == null
        } else {
            downloadJobs.replace(pageIndex, previous, job)
        }
        if (!claimed) {
            job.cancel()
            // Another chain claimed it first, so hand back its job and the chunk size keeps bounding how many
            // downloads run at once
            return launchLoadOnce(page, force)
        }
        job.invokeOnCompletion { downloadJobs.remove(pageIndex, job) }
        job.start()
        return job
    }

    private fun List<ReaderPage>.loadByRollingChunked(
        index: Int,
        chunkStartSize: Int,
        chunkEndSize: Int,
        /* KUN --> */
        force: Boolean = false,
        /* KUN <-- */
        onNewChunks: (List<List<ReaderPage>>) -> Unit = {},
    ) {
        val items = this
        // KUN -->
        // When loading ahead isn't allowed, only the pages around the one being read load. Otherwise the EXH
        // preload amount bounds how far ahead the schedule reaches, or the whole chapter when the aggressive
        // loading option is on.
        val window = when {
            !canLoadAhead() -> (index - 1)..(index + LIMITED_PAGES_AHEAD)
            readerPreferences.aggressivePageLoading.get() -> items.indices
            else -> (index - 1)..(index + preloadSize)
        }
        // KUN <--
        val chunks = buildList {
            items.getOrNull(index)?.let(::add)
            // Next before previous, as reading goes forward
            items.getOrNull(index + 1)?.let(::add)
            items.getOrNull(index - 1)?.let(::add)
            // `items.lastIndex`, not the list being built, whose lastIndex is at most 2 here
            if (index < items.lastIndex - 1) {
                items.subList(index + 2, items.size).let(::addAll)
            }
            if (index > 1) {
                items.subList(0, index - 1).reversed().let(::addAll)
            }
        }
            .filter { it.index in window }
            .rollingChunked(chunkStartSize, chunkEndSize)
            .also(onNewChunks)

        // getPages and selections plan from different threads
        synchronized(chunkProcessLock) {
            chunkProcessJob?.cancel()
            chunkProcessJob = scope.launch {
                for (chunk in chunks) {
                    // Left for another chapter, which gets the bandwidth
                    if (!isBeingRead()) break
                    // KUN -->
                    val jobs = chunk.mapNotNull { page -> launchLoadOnce(page, force) }
                    // KUN <--
                    jobs.joinAll()
                }
            }
        }
    }

    /**
     * Splits the list into chunks with rolling sizes between a starting size and an ending size.
     *
     * The chunking process starts with the given `startSize` and increases by 1 until it reaches
     * the `endSize`, at which point it continues with the `endSize` size for the remaining items.
     */
    private fun <T> List<T>.rollingChunked(startSize: Int, endSize: Int): List<List<T>> {
        // A start size of 0 never advances the index
        require(startSize >= 1) { "startSize must be at least 1, was $startSize" }
        val thisSize = this.size
        val result = ArrayList<List<T>>()
        var chunkSize = startSize
        var index = 0
        while (index < thisSize) {
            val localChunkSize = chunkSize.coerceAtMost(thisSize - index)
            result.add(List(localChunkSize) { this[it + index] })
            index += chunkSize
            if (chunkSize < endSize) chunkSize += 1
        }
        return result
    }

    /**
     * Loads the page, retrieving the image URL and downloading the image if necessary.
     * Downloaded images are stored in the chapter cache.
     *
     * @param page the page whose source image has to be downloaded.
     */
    private suspend fun internalLoadPage(page: ReaderPage, force: Boolean = false) {
        // EXH -->
        // KUN -->
        // Bound concurrent downloads to the user's reader thread count.
        downloadSemaphore.withPermit { internalLoadPageImpl(page, force) }
        // KUN <--
        // EXH <--
    }

    private suspend fun internalLoadPageImpl(page: ReaderPage, force: Boolean = false) {
        try {
            if (page.imageUrl.isNullOrEmpty()) {
                page.status = Page.State.LoadPage
                page.imageUrl = source.getImageUrl(page)
            }
            val imageUrl = page.imageUrl!!

            val file = chapterCache.getImageFile(imageUrl).takeUnless { force } ?: run {
                // Together, so a viewer can't attach a stream after this took the page's
                val live = synchronized(page) {
                    page.status = Page.State.DownloadImage
                    page.downloadStream
                }
                try {
                    // SY -->
                    val imageResponse = source.getImage(page, dataSaver = dataSaver)
                    // SY <--
                    chapterCache.putImage(imageUrl, imageResponse, live)
                        .also { live?.finish() }
                } catch (e: Throwable) {
                    live?.finish(e)
                    throw e
                }
            }

            page.downloadStream = null
            page.stream = {
                try {
                    file.inputStream()
                } catch (e: FileNotFoundException) {
                    // Gone from the cache since, so it's fetched again and shown once it's back
                    page.status = Page.State.Queue
                    launchLoadOnce(page)
                    throw e
                }
            }
            page.status = Page.State.Ready
        } catch (e: Throwable) {
            page.downloadStream = null
            // Also when not a CancellationException, as cancelling the call fails its read with an IOException
            if (e is CancellationException || !currentCoroutineContext().isActive) {
                // Chunk chains get cancelled on every page turn, so a cancelled page isn't an error. Put it back in
                // the queue, otherwise it's stuck in a state no later pass will pick up.
                page.status = Page.State.Queue
                currentCoroutineContext().ensureActive()
                throw e
            }
            page.status = Page.State.Error(e)
        }
    }

    // EXH -->
    fun boostPage(page: ReaderPage) {
        if (page.status == Page.State.Queue) {
            // KUN -->
            // Load the page immediately instead of waiting for the rolling chunk schedule
            val pageIndex = page.index
            val previous = downloadJobs[pageIndex]?.also { it.cancel() }
            scope.launch {
                // Or its end would overwrite this load's status
                previous?.join()
                internalLoadPage(page, force = true)
            }
                .trackAsDownloadJob(pageIndex)
            // KUN <--
        }
    }
    // EXH <--
}

// KUN -->
/**
 * Whether `HttpPageLoader.retryPage` must put the page back in the queue before loading it. A page
 * whose image failed to decode is still `Page.State.Ready` with the broken image cached, and both
 * retry paths only load a queued or errored page, so without queueing it the retry silently does
 * nothing. Pure, so it can be tested without the Android-bound loader.
 */
internal fun retryNeedsQueue(status: Page.State): Boolean = status == Page.State.Ready
// KUN <--

private const val LIMITED_PAGES_AHEAD = 4
