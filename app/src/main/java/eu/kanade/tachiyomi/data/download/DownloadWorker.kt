package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.asFlow
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.activeNetworkState
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import tachiyomi.domain.download.service.DownloadPreferences
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import tachiyomi.i18n.R as I18nR

/**
 * This worker owns the lifecycle of the downloader: it starts the downloader and stops it when the
 * worker is stopped by the system or there's no suitable network available.
 */
class DownloadWorker(private val context: Context, workerParams: WorkerParameters) : CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var downloadManager: DownloadManager

    // KUN -->
    @Inject private lateinit var downloader: Downloader
    // KUN <--

    @Inject private lateinit var downloadPreferences: DownloadPreferences

    init {
        graph.inject(this)
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = applicationContext.notificationBuilder(Notifications.CHANNEL_DOWNLOADER_PROGRESS) {
            setContentTitle(applicationContext.getString(I18nR.string.download_notifier_downloader_title))
            setSmallIcon(android.R.drawable.stat_sys_download)
            setColor(ContextCompat.getColor(applicationContext, R.color.ic_launcher))
            setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.komikku))
        }.build()
        return ForegroundInfo(
            Notifications.ID_DOWNLOAD_CHAPTER_PROGRESS,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    override suspend fun doWork(): Result {
        // KUN -->
        // The lifecycle decisions live in [DownloadWorkerRunner] so the ordering (network check,
        // restore retry, ownership, stop-on-finish) is testable without an Android WorkManager
        // harness; this adapter only binds the worker's Android dependencies to it.
        return DownloadWorkerRunner.run(
            runtime = object : DownloadWorkerRuntime {
                override val isStopped: Boolean
                    get() = this@DownloadWorker.isStopped

                override suspend fun networkIssue(): DownloadNetworkIssue? = this@DownloadWorker.networkIssue()

                override fun networkIssueMessage(issue: DownloadNetworkIssue): String =
                    this@DownloadWorker.networkIssueMessage(issue)

                override suspend fun downloaderStart(): Boolean = downloadManager.downloaderStart()

                override val isRunning: Boolean
                    get() = downloadManager.isRunning

                override val isStartDeferred: Boolean
                    get() = downloader.isStartDeferred

                override val isRestorePending: Boolean
                    get() = downloader.isRestorePending

                override suspend fun downloaderStop(reason: String?) = downloadManager.downloaderStop(reason)

                override suspend fun setForeground() = setForegroundSafely()
            },
            ownership = ownership,
        )
        // KUN <--
    }

    // KUN -->
    private fun networkIssue(): DownloadNetworkIssue? {
        val state = applicationContext.activeNetworkState()
        return DownloadWorkerPolicy.networkIssue(
            isOnline = state.isOnline,
            wifiOnly = downloadPreferences.downloadOnlyOverWifi.get(),
            isWifi = state.isWifi,
        )
    }

    private fun networkIssueMessage(issue: DownloadNetworkIssue): String = when (issue) {
        DownloadNetworkIssue.OFFLINE -> applicationContext.getString(I18nR.string.download_notifier_no_network)
        DownloadNetworkIssue.WIFI_ONLY -> applicationContext.getString(I18nR.string.download_notifier_text_only_wifi)
    }
    // KUN <--

    companion object {
        private const val TAG = "Downloader"

        // KUN -->
        private val ownership = DownloadWorkerOwnership()
        // KUN <--

        fun start(context: Context) {
            // KUN -->
            // Match the WorkManager constraint to the runtime network check: CONNECTED alone so
            // metered Wi-Fi/hotspot still satisfies the request (UNMETERED wrongly blocked it) and
            // toggling `downloadOnlyOverWifi` never leaves an existing UNMETERED request stuck;
            // `DownloadWorkerPolicy.networkIssue` enforces wifi-only at runtime.
            val graph: AppGraph = context.metroGraph()
            start(graph) { tag, policy, request ->
                WorkManager.getInstance(context).enqueueUniqueWork(tag, policy, request)
            }
        }

        /** Enqueues the download request built from [graph]'s preferences; internal for wiring tests. */
        internal fun start(
            graph: AppGraph,
            enqueue: (String, ExistingWorkPolicy, OneTimeWorkRequest) -> Unit,
        ) {
            val request = buildRequest(wifiOnly = graph.downloadPreferences.downloadOnlyOverWifi.get())
            enqueue(TAG, ExistingWorkPolicy.REPLACE, request)
        }

        internal fun buildRequest(wifiOnly: Boolean): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<DownloadWorker>()
                .addTag(TAG)
                .setConstraints(DownloadWorkerPolicy.constraints(wifiOnly))
                .build()
        // KUN <--

        fun isRunningFlow(context: Context): Flow<Boolean> {
            return WorkManager.getInstance(context)
                .getWorkInfosForUniqueWorkLiveData(TAG)
                .asFlow()
                .map { list -> list.count { it.state == WorkInfo.State.RUNNING } == 1 }
        }
    }
}

// KUN -->
/**
 * The worker's lifecycle decisions, kept pure so the JVM can pin them without an Android
 * WorkManager harness.
 */
internal enum class DownloadNetworkIssue {
    /** No validated network connection at all. */
    OFFLINE,

    /** Wi-Fi-only is on but the active network is not Wi-Fi. */
    WIFI_ONLY,
}

/**
 * The side effects [DownloadWorkerRunner] drives, bound to Android by [DownloadWorker.doWork] and
 * to a fake in tests.
 */
internal interface DownloadWorkerRuntime {
    val isStopped: Boolean
    suspend fun networkIssue(): DownloadNetworkIssue?
    fun networkIssueMessage(issue: DownloadNetworkIssue): String
    suspend fun downloaderStart(): Boolean
    val isRunning: Boolean
    val isStartDeferred: Boolean
    val isRestorePending: Boolean
    suspend fun downloaderStop(reason: String?)
    suspend fun setForeground()
}

/**
 * The download worker's actual lifecycle, extracted so ordering and retry decisions are behavioural
 * testable without Android's WorkManager:
 *
 * 1. claim ownership before anything else so an old REPLACE'd worker's finish cannot stop a newer
 *    worker's downloader;
 * 2. a network issue stops/warns once under ownership and retries (WorkManager backoff) instead of
 *    permanently failing or spinning a tight loop;
 * 3. `downloaderStart()` waits for the persisted restore. Nothing started with nothing pending and
 *    no unresolved restore means genuinely nothing to do (success); unresolved persisted entries
 *    (transient DB failure) mean retry with backoff;
 * 4. monitor the running downloader, then retry if a network issue, a deferred start or still
 *    pending restore was observed; stop in `finally` only when this worker is the current owner and
 *    the downloader was running while a network issue or worker stop happened.
 */
internal object DownloadWorkerRunner {
    suspend fun run(
        runtime: DownloadWorkerRuntime,
        ownership: DownloadWorkerOwnership,
        pollInterval: Duration = 1.seconds,
    ): Result {
        val workerId = ownership.claim()
        var networkIssue: DownloadNetworkIssue? = null
        try {
            networkIssue = runtime.networkIssue()
            if (networkIssue != null) {
                // Stop/warn once here even when the downloader is not running (the old top branch did
                // the same); ownership makes that stop safe against a concurrently started worker.
                val message = runtime.networkIssueMessage(networkIssue)
                withContext(NonCancellable) {
                    ownership.finish(workerId) { runtime.downloaderStop(message) }
                }
                return if (DownloadWorkerPolicy.shouldRetryForNetwork(networkIssue)) {
                    Result.retry()
                } else {
                    Result.success()
                }
            }

            val started = runtime.downloaderStart()
            if (!DownloadWorkerPolicy.shouldMonitorAfterStart(started, runtime.isRunning)) {
                // `start()` waits for the persisted queue restore; false with nothing running and
                // nothing unresolved means there is genuinely nothing queued.
                return if (DownloadWorkerPolicy.shouldRetryRestore(runtime.isRestorePending)) {
                    Result.retry()
                } else {
                    Result.success()
                }
            }

            runtime.setForeground()

            while (networkIssue == null && runtime.isRunning) {
                delay(pollInterval)
                networkIssue = runtime.networkIssue()
            }

            return when {
                networkIssue != null -> if (DownloadWorkerPolicy.shouldRetryForNetwork(networkIssue)) {
                    Result.retry()
                } else {
                    Result.success()
                }
                // The downloader's start was deferred behind a stuck previous run; retry with
                // WorkManager backoff instead of silently leaving queued chapters untouched.
                DownloadWorkerPolicy.shouldRetryDeferredStart(runtime.isStartDeferred) -> Result.retry()
                DownloadWorkerPolicy.shouldRetryRestore(runtime.isRestorePending) -> Result.retry()
                else -> Result.success()
            }
        } finally {
            // Stopped by WorkManager means already canceled; NonCancellable still reaches the stop.
            // `finish` runs the ownership check and the stop under one lock so a concurrently
            // claiming replacement cannot have its newly started downloader stopped by this worker.
            withContext(NonCancellable) {
                ownership.finish(workerId) {
                    if (DownloadWorkerPolicy.shouldStopOnFinish(
                            isRunning = runtime.isRunning,
                            networkIssue = networkIssue,
                            isStopped = runtime.isStopped,
                        )
                    ) {
                        runtime.downloaderStop(networkIssue?.let(runtime::networkIssueMessage))
                    }
                }
            }
        }
    }
}

internal object DownloadWorkerPolicy {

    /** Which network problem blocks downloads, if any. */
    fun networkIssue(isOnline: Boolean, wifiOnly: Boolean, isWifi: Boolean): DownloadNetworkIssue? = when {
        !isOnline -> DownloadNetworkIssue.OFFLINE
        wifiOnly && !isWifi -> DownloadNetworkIssue.WIFI_ONLY
        else -> null
    }

    /**
     * A network problem or a restore that is still pending after a transient DB failure retries
     * with WorkManager's backoff (not a tight loop, not a permanent success/failure). A
     * Wi-Fi-only mismatch retries too so the queued work resumes once Wi-Fi returns or the
     * preference is toggled off instead of being stranded.
     */
    fun shouldRetryForNetwork(issue: DownloadNetworkIssue?): Boolean = issue != null

    /**
     * The WorkManager network constraint matching the Wi-Fi-only preference. Always CONNECTED
     * (never UNMETERED): the runtime check decides Wi-Fi-only using `isWifi`, so metered Wi-Fi and
     * hotspots are allowed, and changing the preference is honoured even for an already enqueued
     * request whose constraint cannot be edited.
     */
    fun networkConstraint(wifiOnly: Boolean): NetworkType = NetworkType.CONNECTED

    /** The request constraints built by [DownloadWorker.start]. */
    fun constraints(wifiOnly: Boolean): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(networkConstraint(wifiOnly))
            .build()

    /**
     * Whether a start that found nothing running should retry because persisted entries are still
     * unresolved (transient DB failure) rather than conclude there is no work. A genuinely empty
     * queue leaves [restorePending] false and returns success.
     */
    fun shouldRetryRestore(restorePending: Boolean): Boolean = restorePending

    /**
     * Whether a start that timed out waiting for the previous run should be retried. A user
     * pause/stop clears the deferred flag, so only a stuck handoff reaches this.
     */
    fun shouldRetryDeferredStart(startDeferred: Boolean): Boolean = startDeferred

    /**
     * Whether this worker should proceed to monitor the downloader. `started` means it launched a
     * run; `isRunning` means another (or a REPLACE'd) worker already has one running, which this
     * worker should monitor rather than fail with. Both false means there is nothing queued.
     */
    fun shouldMonitorAfterStart(started: Boolean, isRunning: Boolean): Boolean = started || isRunning

    /**
     * Whether this worker's final block should stop the downloader. Restored original semantics:
     * only a running downloader is stopped from `finally`; ownership itself (only the newest worker
     * reaches this block) is enforced by [DownloadWorkerOwnership.finish].
     */
    fun shouldStopOnFinish(
        isRunning: Boolean,
        networkIssue: DownloadNetworkIssue?,
        isStopped: Boolean,
    ): Boolean = isRunning && (networkIssue != null || isStopped)
}

/**
 * Identifies the newest DownloadWorker invocation in this process. Each worker claims an id at the
 * start of `doWork`; only the current owner may stop the shared downloader when finishing.
 *
 * [claim] and [finish] share one [Mutex] so a replacement cannot claim and start a new downloader
 * between an old worker's ownership check and its stop.
 */
internal class DownloadWorkerOwnership {
    private val mutex = Mutex()
    private val nextId = AtomicLong(0L)

    @Volatile
    private var owner = 0L

    suspend fun claim(): Long = mutex.withLock {
        nextId.incrementAndGet().also { owner = it }
    }

    fun isOwner(id: Long): Boolean = owner == id

    suspend fun finish(id: Long, block: suspend () -> Unit) {
        mutex.withLock {
            if (owner != id) return
            try {
                block()
            } finally {
                owner = 0L
            }
        }
    }
}
// KUN <--
