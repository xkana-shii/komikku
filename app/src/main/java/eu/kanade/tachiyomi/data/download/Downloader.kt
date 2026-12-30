package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.webkit.MimeTypeMap
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.connections.service.WebhookEvent
import eu.kanade.domain.manga.model.forChapter
import eu.kanade.domain.manga.model.getComicInfo
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.library.LibraryUpdateNotifier
import eu.kanade.tachiyomi.data.notification.NotificationHandler
import eu.kanade.tachiyomi.data.webhook.WebhookNotifier
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.DiskUtil.NOMEDIA_FILE
import eu.kanade.tachiyomi.util.storage.saveTo
import exh.source.MERGED_SOURCE_ID
import exh.source.isEhBasedSource
import exh.util.DataSaver
import exh.util.DataSaver.Companion.getImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.core.archive.CbzCrypto
import mihon.core.archive.ZipWriter
import mihon.core.metro.AppCoroutineScope
import mihon.data.cache.ChapterCache
import nl.adaptivity.xmlutil.serialization.XML
import okhttp3.Response
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.MR
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * This class is the one in charge of downloading chapters.
 *
 * Its queue contains the list of chapters to download.
 */
@OptIn(DelicateCoroutinesApi::class)
@Inject
@SingleIn(AppScope::class)
class Downloader(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val context: Context,
    private val provider: DownloadProvider,
    private val cache: DownloadCache,
    private val sourceManager: SourceManager,
    private val chapterCache: ChapterCache,
    private val downloadPreferences: DownloadPreferences,
    private val xml: XML,
    private val getCategories: GetCategories,
    private val getTracks: GetTracks,
    private val store: DownloadStore,
    private val notifier: DownloadNotifier,
    // KNS -->
    private val webhookNotifier: WebhookNotifier,
    // KNS <--
    // SY -->
    private val sourcePreferences: SourcePreferences,
    // SY <--
) {
    /**
     * Queue where active downloads are kept.
     */
    private val _queueState = MutableStateFlow<List<Download>>(emptyList())
    val queueState = _queueState.asStateFlow()

    // Held by every start, stop and queue edit, which come from the main thread, the download worker and the
    // deletion jobs, so a check of isRunning can't interleave with another caller's start or stop
    private val lock = Mutex()

    // Kept when canceled, so the next job can wait for it to finish
    @Volatile
    private var downloaderJob: Job? = null

    // KUN -->
    // Serialises runs and bounds how long a new one waits for a previous job that is stuck in a
    // blocking page write/OCR/network call; the previous job releases this only when it really ends.
    // Internal var so tests can inject a short timeout.
    internal var runHandoff = DownloaderRunHandoff(PREVIOUS_RUN_HANDOFF_TIMEOUT)

    // True when the latest start could not enter because the previous run was still finishing after
    // the handoff timeout. The worker turns this into a retry instead of silently stranding QUEUE.
    @Volatile
    internal var isStartDeferred: Boolean = false
        private set

    // True once a run has started in this process. A queue restored from SharedPreferences has not
    // started one yet, so `queueChapters` may still auto-start it; after a pause/stop it must not.
    @Volatile
    private var hasStarted = false

    // Serialises restore passes: the initial bounded retry loop and a later start()'s retry of
    // entries a transient DB failure left unresolved.
    private val restoreLock = Mutex()

    // True while persisted entries remain unresolved after a restore attempt (transient DB failure
    // or a store read exception). The worker returns Result.retry() instead of success, and a later
    // start() re-attempts the restore from the store once the DB is readable again.
    @Volatile
    internal var isRestorePending: Boolean = false
        private set

    private val restoreJob: Job
    // KUN <--

    /**
     * Whether the downloader is running.
     */
    val isRunning: Boolean
        get() = downloaderJob?.isActive ?: false

    /**
     * Whether the downloader is paused
     */
    @Volatile
    var isPaused: Boolean = false

    init {
        // KUN -->
        // addAllToQueue writes to SharedPreferences, so it must not run on the main thread.
        // Restored downloads are installed in the queue before `commitRestored` touches the store,
        // and entries a DB failure left unresolved stay persisted for the retry loop.
        restoreJob = scope.launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
            restorePersistedQueue()
        }
        // KUN <--
    }

    /**
     * Waits for the persisted queue restore (including its transient-failure retries) to finish.
     */
    // KUN -->
    suspend fun awaitRestore() {
        restoreJob.join()
    }

    private suspend fun restorePersistedQueue() {
        restoreLock.withLock {
            var attempt = 0
            while (true) {
                if (!restoreOnce()) return
                if (attempt >= MAX_RESTORE_RETRIES) return
                attempt++
                delay(RESTORE_RETRY_DELAY_MS)
            }
        }
    }

    /**
     * Runs one restore pass and installs it. Returns true when entries are still unresolved
     * (including a store read failure), so the caller knows the persisted queue may still hold work.
     */
    private suspend fun restoreOnce(): Boolean {
        return try {
            val restored = withContext(Dispatchers.IO) { store.restore() }
            // KUN -->
            // Installing the restored queue and committing its store keys are serialized with
            // every queue edit (queueChapters/updateQueue/dequeue) under the same lock, so a
            // chapter queued between the snapshot and commit cannot have its key deleted.
            lock.withLock {
                if (restored.downloads.isNotEmpty()) {
                    installRestoredDownloads(restored.downloads)
                }
                val kept = queueState.value.filter { it.chapter.id.toString() in restored.handledKeys }
                store.commitRestored(restored, kept)
            }
            // KUN <--
            isRestorePending = restored.hasUnresolved
            restored.hasUnresolved
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Downloader: restoring the persisted queue failed" }
            isRestorePending = true
            true
        }
    }

    /**
     * Retries the persisted queue once a previous attempt exhausted its bounded retries and left
     * entries unresolved. Serialized so concurrent starts cannot double-install; a no-op once the
     * store recovered or another caller cleared the pending flag.
     */
    private suspend fun retryPendingRestore() {
        if (!isRestorePending) return
        restoreLock.withLock {
            if (!isRestorePending) return
            restoreOnce()
        }
    }

    private fun installRestoredDownloads(downloads: List<Download>) {
        _queueState.update { queue ->
            val queuedIds = queue.mapTo(HashSet()) { it.chapter.id }
            val toAdd = downloads.filter { it.chapter.id !in queuedIds }
            toAdd.forEach { it.status = Download.State.QUEUE }
            // KUN -->
            // Merge by persisted order: a chapter queued while the restore was resolving was
            // persisted after the restored entries (the store counter seeds past them), so live
            // and persisted order stay identical instead of flipping restored entries to the end.
            // A stable sort keeps unknown orders at the end in their original relative order.
            (queue + toAdd).sortedBy { it.persistedOrder }
            // KUN <--
        }
    }
    // KUN <--

    /**
     * Starts the downloader. It doesn't do anything if it's already running or there isn't anything
     * to download.
     *
     * @return true if the downloader is started, false otherwise.
     */
    suspend fun start(): Boolean {
        // KUN -->
        // The worker may start before the persisted queue has finished loading; waiting here keeps
        // it from seeing an empty queue and dropping the restored downloads. If the initial bounded
        // restore attempts exhausted while the DB was failing, this retry recovers those entries.
        awaitRestore()
        retryPendingRestore()
        // KUN <--
        return lock.withLock { startLocked() }
    }

    /**
     * Stops the downloader.
     */
    suspend fun stop(reason: String? = null) = lock.withLock { stopLocked(reason) }

    // Download jobs check these under the lock: by the time they get it, chapters may have been queued or the
    // downloader stopped and started again, and that newer run must not be stopped
    private suspend fun stopIfFinished(owner: Job) = lock.withLock {
        if (downloaderJob === owner && owner.isActive && areAllDownloadsFinished()) {
            // KNS -->
            val downloaded = queueState.value.count { it.status == Download.State.DOWNLOADED }
            // KNS <--
            stopLocked()
            // KNS -->
            if (downloaded > 0) {
                webhookNotifier.notify(WebhookEvent.DOWNLOADS_FINISHED, data = mapOf("chapters" to downloaded.toString()))
            }
            // KNS <--
        }
    }

    private suspend fun stopIfCurrent(owner: Job) = lock.withLock {
        if (downloaderJob === owner && owner.isActive) stopLocked()
    }

    /**
     * Pauses and stops the downloader, keeping the queue for a later start
     */
    suspend fun pause() = lock.withLock {
        pauseLocked()
        stopLocked()
    }

    /**
     * Removes everything from the queue.
     */
    suspend fun clearQueue() = lock.withLock {
        cancelDownloaderJob()
        // KUN -->
        isStartDeferred = false
        // Explicit clear removes the persisted entries, including unresolved ones, so no later
        // start/worker run should retry a restore for them.
        isRestorePending = false
        // KUN <--

        internalClearQueue()
        notifier.dismissProgress()
    }

    private fun startLocked(): Boolean {
        if (isRunning || queueState.value.isEmpty()) {
            return false
        }

        // KMK -->
        notifier.dismissPaused()
        // KMK <--

        val pending = queueState.value.filter { it.status != Download.State.DOWNLOADED }
        pending.forEach { if (it.status != Download.State.QUEUE) it.status = Download.State.QUEUE }

        isPaused = false

        // KUN -->
        hasStarted = true
        isStartDeferred = false
        // KUN <--
        launchDownloaderJob()

        return pending.isNotEmpty()
    }

    private fun stopLocked(reason: String? = null) {
        cancelDownloaderJob()
        // KUN -->
        isStartDeferred = false
        // KUN <--
        queueState.value
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach { it.status = Download.State.ERROR }

        if (reason != null) {
            notifier.onWarning(reason)
            return
        }

        if (isPaused && queueState.value.isNotEmpty()) {
            notifier.onPaused()
        } else {
            notifier.onComplete()
        }

        isPaused = false
    }

    private fun pauseLocked() {
        cancelDownloaderJob()
        // KUN -->
        isStartDeferred = false
        // KUN <--
        queueState.value
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach { it.status = Download.State.QUEUE }
        isPaused = true
    }

    /**
     * Prepares the subscriptions to start downloading.
     */
    private fun launchDownloaderJob() {
        if (isRunning) return

        // KUN -->
        downloaderJob = scope.launch {
            // Page writes block, so a canceled job can still be writing the pages this one would
            // start on. `runHandoff` waits for that job's real completion, cancellably, and bounds
            // the wait; a timed-out start logs and leaves the queue intact instead of overlapping.
            val entered = runHandoff.withRun {
                isStartDeferred = false
                val owner = currentCoroutineContext().job

                val activeDownloadsFlow = combine(
                    queueState,
                    downloadPreferences.parallelSourceLimit.changes(),
                ) { a, b -> a to b }.transformLatest { (queue, parallelCount) ->
                    while (true) {
                        val activeDownloads = queue.asSequence()
                            // Ignore completed downloads, leave them in the queue
                            .filter { it.status.value <= Download.State.DOWNLOADING.value }
                            .groupBy { it.source }
                            .toList()
                            .take(parallelCount)
                            .map { (_, downloads) -> downloads.first() }
                        emit(activeDownloads)

                        if (activeDownloads.isEmpty()) break
                        // Suspend until a download enters the ERROR state
                        val activeDownloadsErroredFlow =
                            combine(activeDownloads.map(Download::statusFlow)) { states ->
                                states.contains(Download.State.ERROR)
                            }.filter { it }
                        activeDownloadsErroredFlow.first()
                    }
                }
                    .distinctUntilChanged()

                // Use supervisorScope to cancel child jobs when the downloader job is cancelled
                supervisorScope {
                    val sourceJobs = mutableMapOf<HttpSource, Job>()
                    val downloadJobs = ConcurrentHashMap<Download, Job>()

                    // A source runs several of its chapters at once, so a removed one is stopped by itself
                    launch {
                        queueState.collect { queue ->
                            downloadJobs.keys.filter { it !in queue }.forEach { downloadJobs.remove(it)?.cancel() }
                        }
                    }

                    activeDownloadsFlow.collectLatest { activeDownloads ->
                        val activeSources = activeDownloads.map { it.source }
                        val sourceJobsToStop = sourceJobs.filter { it.key !in activeSources }
                        sourceJobsToStop.forEach { (source, job) ->
                            job.cancel()
                            sourceJobs.remove(source)
                        }

                        val sourcesToStart = activeSources.filter { it !in sourceJobs }
                        sourcesToStart.forEach { source ->
                            sourceJobs[source] = launchSourceJob(source, downloadJobs, owner)
                        }
                    }
                }
            }
            if (entered == null) {
                isStartDeferred = true
                logcat(LogPriority.WARN) {
                    "Downloader: previous run still active after ${PREVIOUS_RUN_HANDOFF_TIMEOUT}; not starting another"
                }
            }
        }
        // KUN <--
    }

    /**
     * Downloads the queued chapters of [source] in queue order. They share the source's page slots, and the next
     * chapter starts once every page of the current one has a slot, so slots don't sit idle while a chapter's last
     * pages finish and it's archived.
     */
    private fun CoroutineScope.launchSourceJob(
        source: HttpSource,
        downloadJobs: MutableMap<Download, Job>,
        owner: Job,
    ) = launch(Dispatchers.IO) {
        val slots = Semaphore(downloadPreferences.parallelPageLimit.get())
        while (true) {
            // A canceled job can mark a chapter as downloading after it's been reset, so that counts as waiting too
            val download = queueState
                .map { queue ->
                    queue.firstOrNull {
                        it.source == source &&
                            (it.status == Download.State.QUEUE || it.status == Download.State.DOWNLOADING) &&
                            it !in downloadJobs
                    }
                }
                .filterNotNull()
                .first()
            val pagesStarted = CompletableDeferred<Unit>()
            val job = launchDownloadJob(download, slots, pagesStarted, owner)
            downloadJobs[download] = job
            job.invokeOnCompletion {
                downloadJobs.remove(download, job)
                // A job canceled before it starts never reaches its finally block
                pagesStarted.complete(Unit)
            }
            pagesStarted.await()
        }
    }

    private fun CoroutineScope.launchDownloadJob(
        download: Download,
        slots: Semaphore,
        pagesStarted: CompletableDeferred<Unit>,
        owner: Job,
    ) = launch(Dispatchers.IO) {
        try {
            // Removed from the queue between being picked and starting
            if (download !in queueState.value) return@launch

            downloadChapter(download, slots, pagesStarted)

            // Remove successful download from queue
            if (download.status == Download.State.DOWNLOADED) {
                removeFromQueue(download)
            }
            stopIfFinished(owner)
        } catch (e: Throwable) {
            // KUN -->
            // Rethrows only when this job itself was cancelled; an extension's own
            // CancellationException fails this download like any other error below.
            currentCoroutineContext().ensureActive()
            // KUN <--
            logcat(LogPriority.ERROR, e)
            notifier.onError(e.message)
            stopIfCurrent(owner)
        } finally {
            // Also when the chapter fails before its pages, so the source moves on to the next one
            pagesStarted.complete(Unit)
        }
    }

    /**
     * Destroys the downloader subscriptions.
     */
    private fun cancelDownloaderJob() {
        downloaderJob?.cancel()
    }

    /**
     * Creates a download object for every chapter and adds them to the downloads queue.
     *
     * @param manga the manga of the chapters to download.
     * @param chapters the list of chapters to download.
     * @param autoStart whether to start the downloader after enqueing the chapters.
     * @return true if the downloader should be started.
     */
    suspend fun queueChapters(manga: Manga, chapters: List<Chapter>, autoStart: Boolean): Boolean {
        if (chapters.isEmpty()) return false

        val source = sourceManager.get(manga.source) as? HttpSource ?: return false

        // KMK -->
        if (source.id == MERGED_SOURCE_ID) return false
        // KMK <--

        val chaptersToQueue = withContext(Dispatchers.IO) {
            val downloadedChapterIds = provider.findDownloadedChapterIds(chapters, manga, source)
            val queuedChapterIds = queueState.value.mapTo(HashSet()) { it.chapter.id }
            chapters
                // Filter out those already downloaded.
                .filter { it.id !in downloadedChapterIds }
                .asSequence()
                // Add chapters to queue from the start.
                .sortedByDescending { it.sourceOrder }
                // Filter out those already enqueued.
                .filter { it.id !in queuedChapterIds }
                // Create a download for each one.
                .map { Download(source, manga, it) }
                .toList()
        }

        if (chaptersToQueue.isNotEmpty()) {
            // KUN -->
            // Serialized with restore's install/commit so a chapter queued during the restore
            // cannot have its freshly persisted key removed by the commit's snapshot. `wasEmpty`
            // is sampled under the same lock as the append so a restore installing concurrently
            // cannot invert the auto-start decision against the live queue state.
            val shouldAutoStart = lock.withLock {
                val wasEmpty = queueState.value.isEmpty()
                addAllToQueue(chaptersToQueue)
                // A restored queue has not started a run yet (`!hasStarted`), so queueing chapters
                // on top of it must still auto-start it; after a pause/stop `hasStarted` keeps the
                // old rule.
                autoStart && (wasEmpty || !hasStarted)
            }
            // KUN <--

            // Start downloader if needed
            // KUN -->
            if (shouldAutoStart) {
                // KUN <--
                val queuedDownloads = queueState.value.count { it.source !is UnmeteredSource }
                val maxDownloadsFromSource = queueState.value
                    .groupBy { it.source }
                    .filterKeys { it !is UnmeteredSource }
                    .maxOfOrNull { it.value.size }
                    ?: 0
                if (
                    queuedDownloads > DOWNLOADS_QUEUED_WARNING_THRESHOLD ||
                    maxDownloadsFromSource > CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD
                ) {
                    notifier.onWarning(
                        context.stringResource(
                            MR.strings.download_queue_size_warning,
                            context.stringResource(MR.strings.app_name),
                        ),
                        WARNING_NOTIF_TIMEOUT_MS,
                        NotificationHandler.openUrl(context, LibraryUpdateNotifier.HELP_WARNING_URL),
                    )
                }
                return true
            }
        }
        return false
    }

    /**
     * Downloads a chapter.
     *
     * @param download the chapter to be downloaded.
     * @param slots the page download slots of the chapter's source.
     * @param pagesStarted completed once every page has a slot.
     */
    private suspend fun downloadChapter(download: Download, slots: Semaphore, pagesStarted: CompletableDeferred<Unit>) {
        // KMK -->
        if (download.source.id == MERGED_SOURCE_ID) return
        // KMK <--

        val mangaDir = provider.getMangaDir(/* SY --> */ download.manga.ogTitle /* SY <-- */, download.source).getOrElse { e ->
            download.status = Download.State.ERROR
            notifier.onError(e.message, download.chapter.name, download.manga.title, download.manga.id)
            return
        }

        val availSpace = DiskUtil.getAvailableStorageSpace(mangaDir)
        if (availSpace != -1L && availSpace < MIN_DISK_SPACE) {
            download.status = Download.State.ERROR
            notifier.onError(
                context.stringResource(MR.strings.download_insufficient_space),
                download.chapter.name,
                download.manga.title,
                download.manga.id,
            )
            return
        }

        val chapterDirname = provider.getChapterDirName(
            download.chapter.name,
            download.chapter.scanlator,
            download.chapter.url,
        )

        // Being stopped after the download is moved into place but before it's indexed leaves a finished download
        // on disk that is still queued, and downloading it again would save a second copy next to it
        if (mangaDir.findFile("$chapterDirname.cbz") != null || mangaDir.findFile(chapterDirname) != null) {
            mangaDir.findFile(chapterDirname + TMP_DIR_SUFFIX)?.delete()
            cache.addChapter(chapterDirname, mangaDir, download.manga)
            download.status = Download.State.DOWNLOADED
            return
        }

        val tmpDir = mangaDir.createDirectory(chapterDirname + TMP_DIR_SUFFIX)!!

        try {
            // If the page list already exists, start from the file
            val pageList = download.pages ?: run {
                // Otherwise, pull page list from network and add them to download object
                val pages = download.source.getPageList(download.chapter.toSChapter())

                if (pages.isEmpty()) {
                    throw Exception(context.stringResource(MR.strings.page_list_empty_error))
                }
                // Don't trust index from source
                val reIndexedPages = pages.mapIndexed { index, page ->
                    Page(index, page.url, page.imageUrl, page.musicKey)
                }
                download.pages = reIndexedPages
                reIndexedPages
            }

            val dataSaver = if (sourcePreferences.dataSaverDownloader.get()) {
                DataSaver(download.source, sourcePreferences)
            } else {
                DataSaver.NoOp
            }

            download.status = Download.State.DOWNLOADING

            // Start downloading images, consider we can have downloaded images already
            coroutineScope {
                pageList.forEach { page ->
                    slots.acquire()
                    // Released on completion, since a page canceled before it starts never runs its body
                    launch(Dispatchers.IO) {
                        // Fetch image URL if necessary
                        if (page.imageUrl.isNullOrEmpty()) {
                            page.status = Page.State.LoadPage
                            try {
                                page.imageUrl = download.source.getImageUrl(page)
                            } catch (e: Throwable) {
                                // KUN -->
                                // Rethrows only when this job itself was cancelled; an extension's own
                                // CancellationException fails this page below.
                                currentCoroutineContext().ensureActive()
                                // KUN <--
                                page.status = Page.State.Error(e)
                            }
                        }

                        getOrDownloadImage(page, download, tmpDir, dataSaver)
                        notifier.onProgressChange(download)
                    }.invokeOnCompletion { slots.release() }
                }
                pagesStarted.complete(Unit)
            }

            // Do after download completes

            if (!isDownloadSuccessful(download, tmpDir)) {
                download.status = Download.State.ERROR
                return
            }

            downloadMusic(pageList, download.source, tmpDir)

            createComicInfoFiles(mangaDir, tmpDir, download.manga, download.chapter, download.source)

            // Only rename the directory if it's downloaded
            if (downloadPreferences.saveChaptersAsCBZ.get()) {
                archiveChapter(mangaDir, chapterDirname, tmpDir)
            } else {
                tmpDir.renameTo(chapterDirname)
            }
            cache.addChapter(chapterDirname, mangaDir, download.manga)

            DiskUtil.createNoMediaFile(tmpDir, context)

            download.status = Download.State.DOWNLOADED
        } catch (error: Throwable) {
            // KUN -->
            // Rethrows only when this job itself was cancelled; an extension's own
            // CancellationException marks the chapter as an error below.
            currentCoroutineContext().ensureActive()
            // KUN <--
            // If the page list threw, it will resume here
            logcat(LogPriority.ERROR, error)
            download.status = Download.State.ERROR
            notifier.onError(error.message, download.chapter.name, download.manga.title, download.manga.id)
        }
    }

    /**
     * Gets the image from the filesystem if it exists or downloads it otherwise.
     *
     * @param page the page to download.
     * @param download the download of the page.
     * @param tmpDir the temporary directory of the download.
     */
    private suspend fun getOrDownloadImage(page: Page, download: Download, tmpDir: UniFile, dataSaver: DataSaver) {
        // If the image URL is empty, do nothing
        if (page.imageUrl == null) {
            return
        }

        val digitCount = (download.pages?.size ?: 0).toString().length.coerceAtLeast(3)
        val filename = "%0${digitCount}d".format(Locale.ENGLISH, page.index + 1)

        // Try to find the image file
        val imageFile = tmpDir.listFiles()?.firstOrNull {
            isDownloadedPageImage(it.name ?: return@firstOrNull false, filename)
        }

        try {
            // If the image is already downloaded, do nothing. Otherwise download from network
            val file = when {
                imageFile != null -> imageFile
                else -> copyImageFromCache(page.imageUrl!!, tmpDir, filename)
                    ?: downloadImage(page, download.source, tmpDir, filename, dataSaver)
            }

            // When the page is ready, set progress (just in case) and status
            page.progress = 100
            page.status = Page.State.Ready
        } catch (e: Throwable) {
            // KUN -->
            // Rethrows only when this job itself was cancelled; an extension's own
            // CancellationException marks this page as an error below.
            currentCoroutineContext().ensureActive()
            // KUN <--
            // Mark this page as error and allow to download the remaining
            page.progress = 0
            page.status = Page.State.Error(e)
            notifier.onError(e.message, download.chapter.name, download.manga.title, download.manga.id)
        }
    }

    /**
     * Downloads the image from network to a file in tmpDir.
     *
     * @param page the page to download.
     * @param source the source of the page.
     * @param tmpDir the temporary directory of the download.
     * @param filename the filename of the image.
     */
    private suspend fun downloadImage(
        page: Page,
        source: HttpSource,
        tmpDir: UniFile,
        filename: String,
        dataSaver: DataSaver,
    ): UniFile {
        page.status = Page.State.DownloadImage
        page.progress = 0
        return flow {
            val file = tmpDir.findFile("$filename.tmp")
                ?: tmpDir.createFile("$filename.tmp")!!

            try {
                source.getImage(page, file.length(), dataSaver).use {
                    it.body.source().saveTo(
                        // If the server supports partial downloads (HTTP 206),
                        // append to the existing file.
                        // Otherwise, start from scratch and overwrite the file.
                        stream = file.openOutputStream(it.code == 206),
                    )
                    val extension = getImageExtension(it, file)
                    file.renameTo("$filename.$extension")
                }
            } catch (e: HttpException) {
                if (e.code == 416) {
                    file.delete()
                }
                throw e
            }
            emit(file)
        }
            // Retry 3 times, waiting 2, 4 and 8 seconds between attempts.
            .retryWhen { _, attempt ->
                if (attempt < 3) {
                    delay((2L shl attempt.toInt()).seconds)
                    if (source.isEhBasedSource()) {
                        page.imageUrl = source.getImageUrl(page)
                    }
                    true
                } else {
                    false
                }
            }
            .first()
    }

    /**
     * Copies the image from cache to file in tmpDir, or returns null when it isn't cached.
     *
     * @param imageUrl the url of the image.
     * @param tmpDir the temporary directory of the download.
     * @param filename the filename of the image.
     */
    private suspend fun copyImageFromCache(imageUrl: String, tmpDir: UniFile, filename: String): UniFile? {
        val tmpFile = chapterCache.openImage(imageUrl)?.use { input ->
            // Delete temp file if it exists
            tmpDir.findFile("$filename.tmp")?.delete()
            tmpDir.createFile("$filename.tmp")!!.also { tmpFile ->
                tmpFile.openOutputStream().use { output ->
                    input.copyTo(output)
                }
            }
        } ?: return null
        chapterCache.removeImage(imageUrl)
        val extension = tmpFile.openInputStream().use { ImageUtil.findImageType(it) } ?: return tmpFile
        tmpFile.renameTo("$filename.${extension.extension}")
        return tmpFile
    }

    /**
     * Returns the extension of the downloaded image from the network response, or if it's null,
     * analyze the file. If everything fails, assume it's a jpg.
     *
     * @param response the network response of the image.
     * @param file the file where the image is already downloaded.
     */
    private fun getImageExtension(response: Response, file: UniFile): String {
        val mime = response.body.contentType()?.run { if (type == "image") "image/$subtype" else null }
        return ImageUtil.getExtensionFromMimeType(mime) { file.openInputStream() }
    }

    /**
     * Checks if the download was successful.
     *
     * @param download the download to check.
     * @param tmpDir the directory where the download is currently stored.
     */
    private fun isDownloadSuccessful(
        download: Download,
        tmpDir: UniFile,
    ): Boolean {
        // Page list hasn't been initialized
        val downloadPageCount = download.pages?.size ?: return false

        // Ensure that all pages have been downloaded
        if (download.downloadedImages != downloadPageCount) {
            return false
        }

        // Ensure that the chapter folder has all the pages
        val downloadedImagesCount = tmpDir.listFiles().orEmpty().count {
            val fileName = it.name.orEmpty()
            when {
                fileName in listOf(COMIC_INFO_FILE, NOMEDIA_FILE) -> false
                DownloadedMusic.isMusicFile(fileName) -> false
                fileName.endsWith(".tmp") -> false
                // Only count the first split page and not the others
                fileName.contains("__") && !fileName.endsWith("__001.jpg") -> false
                else -> true
            }
        }
        return downloadedImagesCount == downloadPageCount
    }

    /**
     * Checks if the file name matches a downloaded page image.
     *
     * @param fileName Name of the file to check
     * @param pagePrefix Expected page prefix (e.g., "001")
     */
    private fun isDownloadedPageImage(fileName: String, pagePrefix: String): Boolean =
        !fileName.endsWith(".tmp") && (
            fileName.startsWith("$pagePrefix.") ||
                fileName.startsWith("${pagePrefix}__001.")
            )

    private suspend fun downloadMusic(pages: List<Page>, source: HttpSource, tmpDir: UniFile) {
        val ranges = DownloadedMusic.trackRanges(pages)
        if (ranges.isEmpty() || tmpDir.findFile(DownloadedMusic.FILE) != null) return
        val tracks = withContext(Dispatchers.IO) {
            ranges.mapIndexedNotNull { i, (firstPage, range) ->
                downloadTrack(source, firstPage, range, tmpDir, "music_%02d".format(i + 1))
            }
        }
        if (tracks.isEmpty()) return
        tmpDir.createFile(DownloadedMusic.FILE)!!.openOutputStream().use {
            it.write(DownloadedMusic.encode(DownloadedMusic(tracks)).toByteArray())
        }
    }

    /** Saves one track, or skips it when it fails so the chapter's pages still count as downloaded. */
    private suspend fun downloadTrack(
        source: HttpSource,
        firstPage: Page,
        range: IntRange,
        tmpDir: UniFile,
        name: String,
    ): DownloadedMusic.Track? {
        return try {
            val request = source.getMusicRequest(firstPage)
            val response = source.client.newCall(request).awaitSuccess()
            val mimeType = response.body.contentType()?.let { "${it.type}/${it.subtype}" }
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "audio"
            val requestedName = "$name.$extension"
            tmpDir.findFile(requestedName)?.delete()
            val file = tmpDir.createFile(requestedName)!!
            response.body.source().saveTo(file.openOutputStream())
            // The storage provider may change the extension to match the file's type
            DownloadedMusic.Track(file.name!!, range.first, range.last + 1)
            // KNS --> rethrows only when this job itself was cancelled
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            // KNS <--
            logcat(LogPriority.ERROR, e) { "Failed to download music for pages $range" }
            null
        }
    }

    /**
     * Archive the chapter pages as a CBZ.
     */
    private fun archiveChapter(
        mangaDir: UniFile,
        dirname: String,
        tmpDir: UniFile,
    ) {
        // SY -->
        val encrypt = CbzCrypto.getPasswordProtectDlPref() && CbzCrypto.isPasswordSet()
        // SY <--

        val zip = mangaDir.createFile("$dirname.cbz$TMP_DIR_SUFFIX")
        if (zip?.isFile != true) throw Exception("Failed to create CBZ file for downloaded chapter")
        ZipWriter(context, zip, /* SY --> */ encrypt /* SY <-- */).use { writer ->
            tmpDir.listFiles()?.forEach { file ->
                writer.write(file)
            }
        }
        zip.renameTo("$dirname.cbz")
        tmpDir.delete()
    }

    /**
     * Creates a ComicInfo.xml file for the chapter and one for its entry, each in its own directory.
     */
    private suspend fun createComicInfoFiles(
        mangaDir: UniFile,
        chapterDir: UniFile,
        manga: Manga,
        chapter: Chapter,
        source: HttpSource,
    ) {
        val categories = getCategories.await(manga.id).map { it.name.trim() }.takeUnless { it.isEmpty() }
        val trackUrls = getTracks.await(manga.id).map { it.remoteUrl.trim() }.filter { it.isNotEmpty() }
        val mangaUrl = runCatching { source.getMangaUrl(manga.toSManga()) }.getOrNull()
        val urls = trackUrls + listOfNotNull(mangaUrl) + manga.externalLinks.map { it.url }

        val mangaInfo = manga.getComicInfo(urls, categories, source.name)
        val chapterInfo = mangaInfo.forChapter(
            chapter = chapter,
            urls = listOf(source.getChapterUrl(chapter.toSChapter()).trim()) + urls,
            pageCount = chapterDir.listFiles().orEmpty().count { it.name != COMIC_INFO_FILE },
        )

        writeComicInfo(chapterDir, chapterInfo)
        try {
            writeComicInfo(mangaDir, mangaInfo)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to save the details of ${manga.title}" }
        }
    }

    private fun writeComicInfo(dir: UniFile, comicInfo: ComicInfo) {
        // Remove the old file
        dir.findFile(COMIC_INFO_FILE)?.delete()
        dir.createFile(COMIC_INFO_FILE)!!.openOutputStream().use {
            val comicInfoString = xml.encodeToString(ComicInfo.serializer(), comicInfo)
            it.write(comicInfoString.toByteArray())
        }
    }

    /**
     * Returns true if all the queued downloads are in DOWNLOADED or ERROR state.
     */
    private fun areAllDownloadsFinished(): Boolean {
        return queueState.value.none { it.status.value <= Download.State.DOWNLOADING.value }
    }

    private fun addAllToQueue(downloads: List<Download>) {
        _queueState.update { queue ->
            // Callers filter off the queue's thread, so a chapter may have been queued in the meantime
            val queuedChapterIds = queue.mapTo(HashSet()) { it.chapter.id }
            val toAdd = downloads.filter { it.chapter.id !in queuedChapterIds }
            toAdd.forEach { download ->
                download.status = Download.State.QUEUE
            }
            store.addAll(toAdd)
            queue + toAdd
        }
    }

    private fun removeFromQueue(download: Download) {
        _queueState.update {
            store.remove(download)
            if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                download.status = Download.State.NOT_DOWNLOADED
            }
            it - download
        }
    }

    private inline fun removeFromQueueIf(predicate: (Download) -> Boolean) {
        _queueState.update { queue ->
            val downloads = queue.filter { predicate(it) }
            store.removeAll(downloads)
            downloads.forEach { download ->
                if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            queue - downloads.toSet()
        }
    }

    private fun removeFromQueue(chapters: List<Chapter>) {
        val chapterIds = chapters.map { it.id }
        removeFromQueueIf { it.chapter.id in chapterIds }
    }

    suspend fun removeFromQueue(manga: Manga) = lock.withLock {
        removeFromQueueIf { it.manga.id == manga.id }
    }

    private fun internalClearQueue() {
        _queueState.update {
            it.forEach { download ->
                if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            store.clear()
            emptyList()
        }
    }

    /**
     * Replaces the queue with [transform] applied to the current queue. It runs under the lock, so downloads
     * queued or removed meanwhile aren't lost to a stale copy of the queue.
     */
    suspend fun updateQueue(transform: (List<Download>) -> List<Download>) = editQueue {
        // One update, since chapters are queued without the lock
        _queueState.update { queue ->
            val downloads = transform(queue).distinctBy { it.chapter.id }
            val kept = downloads.mapTo(HashSet()) { it.chapter.id }
            queue.forEach { download ->
                if (download.chapter.id !in kept &&
                    (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE)
                ) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            downloads.forEach { it.status = Download.State.QUEUE }
            // KUN -->
            // Replace only the live queue entries; entries still unresolved from a failed restore
            // are not in `queue` and must stay persisted for a later restore.
            store.replaceQueue(previous = queue, downloads = downloads)
            // KUN <--
            downloads
        }
    }

    /**
     * Removes [chapters] from the queue, keeping the state of the downloads that stay.
     */
    suspend fun dequeue(chapters: List<Chapter>) = editQueue {
        removeFromQueue(chapters)
    }

    private suspend inline fun editQueue(edit: () -> Unit) = lock.withLock {
        val wasRunning = isRunning
        if (wasRunning) pauseLocked()

        edit()

        if (wasRunning) {
            if (queueState.value.isEmpty()) stopLocked() else startLocked()
        }
    }

    companion object {
        const val TMP_DIR_SUFFIX = "_tmp"
        const val WARNING_NOTIF_TIMEOUT_MS = 30_000L
        const val CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD = 15
        private const val DOWNLOADS_QUEUED_WARNING_THRESHOLD = 30
        // KUN -->
        private const val MAX_RESTORE_RETRIES = 3
        private const val RESTORE_RETRY_DELAY_MS = 100L
        private val PREVIOUS_RUN_HANDOFF_TIMEOUT = 60.seconds
        // KUN <--
    }
}

// Arbitrary minimum required space to start a download: 200 MB
private const val MIN_DISK_SPACE = 200L * 1024 * 1024

// KUN -->
/**
 * Hands the live downloader slot from one run to the next without letting two runs touch the same
 * temp directories at once.
 *
 * The previous job can still be inside a blocking page write, archive or OCR call after it was
 * cancelled, so a new run must wait for it to really finish — but only up to [timeout]. Waiting is
 * cancellable (a stop while waiting returns immediately), and a timeout leaves the queue untouched
 * instead of overlapping runs. A timed-out run logs in `Downloader.launchDownloaderJob`.
 */
internal class DownloaderRunHandoff(
    private val timeout: Duration,
) {
    private val mutex = Mutex()

    suspend fun <T> withRun(block: suspend () -> T): T? {
        var locked = false
        return try {
            withTimeoutOrNull(timeout) {
                mutex.lock()
                locked = true
            } ?: return null
            currentCoroutineContext().ensureActive()
            block()
        } finally {
            if (locked) mutex.unlock()
        }
    }
}
// KUN <--
