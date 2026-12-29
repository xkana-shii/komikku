package eu.kanade.tachiyomi.data.sync

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.zacsweers.metro.Inject
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.SyncStatus
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.sync.drive.DriveLibrary
import eu.kanade.tachiyomi.util.system.isOnline
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.app.di.appGraph
import mihon.core.metro.metroGraph
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.PruneCategoryReferences
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.repository.SavedSearchRepository
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.sync.repository.SyncRepository
import java.util.concurrent.TimeUnit

// KUN -->
/**
 * One-shot "upload the whole library" request, carried in this run's input data. It is not a
 * persisted preference: a force request applies to a single sync and is dropped afterwards.
 */
internal const val FORCE_FULL_SYNC_KEY = "force_full"

internal fun Data.forceFullRequested(): Boolean = getBoolean(FORCE_FULL_SYNC_KEY, false)

/**
 * One-shot SyncYomi repair request: make this device's versions authoritative before uploading.
 * Like [FORCE_FULL_SYNC_KEY], it only applies to the run that carries it.
 */
internal const val FORCE_PUSH_SYNC_KEY = "force_push"

internal fun Data.forcePushRequested(): Boolean = getBoolean(FORCE_PUSH_SYNC_KEY, false)
// KUN <--

class SyncDataJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var syncRepository: SyncRepository

    @Inject private lateinit var chapterRepository: ChapterRepository

    @Inject private lateinit var historyRepository: HistoryRepository

    @Inject private lateinit var categoryRepository: CategoryRepository

    // KUN -->
    @Inject private lateinit var mangaRepository: MangaRepository
    // KUN <--

    @Inject private lateinit var syncPreferences: SyncPreferences

    @Inject private lateinit var getCategories: GetCategories

    // KUN -->
    @Inject private lateinit var pruneCategoryReferences: PruneCategoryReferences

    @Inject private lateinit var downloadManager: DownloadManager

    @Inject private lateinit var sourceManager: SourceManager

    @Inject private lateinit var savedSearchRepository: SavedSearchRepository

    @Inject private lateinit var sourceCategoryRepository: SourceCategoryRepository

    @Inject private lateinit var pendingTombstones: PendingTombstones

    @Inject private lateinit var chapterActions: SyncChapterActions
    // KUN <--

    // KNS -->
    @Inject private lateinit var preSyncBackup: PreSyncBackup

    @Inject private lateinit var driveLibrary: DriveLibrary
    // KNS <--

    @Inject private lateinit var backupCreatorFactory: BackupCreator.Factory

    @Inject private lateinit var mangaRestorer: MangaRestorer

    private val notifier by lazy { SyncNotifier(context, graph.securityPreferences, graph.syncStatus) }

    override suspend fun doWork(): Result {
        graph.inject(this)
        // KUN -->
        // An automatic run may be retried when it fails on the connection; a manual one is the user
        // waiting for an answer and always reports its outcome as it is.
        val automatic = tags.contains(TAG_AUTO)
        // KUN <--
        if (automatic) {
            if (!context.isOnline()) {
                return Result.retry()
            }
            // Find a running manual worker. If exists, try again next time
            if (context.workManager.isRunning(TAG_MANUAL)) {
                return Result.retry()
            }
        }

        // KNS --> Scheduled and manual work have different WorkManager names. Serialize their runs.
        if (!runMutex.tryLock()) return Result.retry()
        return try {
            graph.syncStatus.start()
            setForegroundSafely()
            // KNS <--
            // KUN -->
            // A CoroutineWorker runs doWork on Dispatchers.Default, but a full-library sync stages
            // hundreds of megabytes through disk-backed files: the sync itself runs on the IO
            // dispatcher, so its file I/O does not block the CPU pool.
            val outcome = withIOContext {
                SyncManager(
                    context = context,
                    syncRepository = syncRepository,
                    chapterRepository = chapterRepository,
                    historyRepository = historyRepository,
                    categoryRepository = categoryRepository,
                    // KUN -->
                    mangaRepository = mangaRepository,
                    // KUN <--
                    syncPreferences = syncPreferences,
                    getCategories = getCategories,
                    // KUN -->
                    pruneCategoryReferences = pruneCategoryReferences,
                    downloadManager = downloadManager,
                    sourceManager = sourceManager,
                    savedSearchRepository = savedSearchRepository,
                    sourceCategoryRepository = sourceCategoryRepository,
                    pendingTombstones = pendingTombstones,
                    chapterActions = chapterActions,
                    // KUN <--
                    // KNS -->
                    preSyncBackup = preSyncBackup,
                    driveLibrary = driveLibrary,
                    // KNS <--
                    backupCreatorFactory = backupCreatorFactory,
                    notifier = notifier,
                    restorer = mangaRestorer,
                    json = graph.json,
                ).syncData(
                    // KUN -->
                    forceFull = inputData.forceFullRequested(),
                    forcePush = inputData.forcePushRequested(),
                    // KUN <--
                )
            }
            // A connectivity failure is retried by WorkManager (bounded); anything else is left for
            // the next scheduled run, as before.
            resultOf(outcome, automatic)
            // KUN <--
        } catch (e: OutOfMemoryError) {
            logcat(LogPriority.ERROR, e)
            notifier.showSyncError("Not enough memory to sync this library")
            // KNS --> Avoid looping an allocation failure with the same full payload.
            Result.failure()
            // KNS <--
            // SY <--
        } catch (e: CancellationException) {
            // KUN -->
            // A cancelled run is not a failure: WorkManager must see it as cancelled, not retried.
            // KUN <--
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            notifier.showSyncError(e.message)
            // KNS --> Retry connectivity failures; anything else is a failed run, not a success.
            resultOf(outcomeOf(e), automatic)
            // KNS <--
        } finally {
            // KNS --> The gate is released even if status cleanup itself fails.
            try {
                // KMK -->
                graph.syncStatus.stop()
                // KMK <--
            } finally {
                runMutex.unlock()
            }
            // KNS <--
        }
    }

    // KUN -->
    private fun resultOf(outcome: SyncOutcome, automatic: Boolean): Result =
        // KNS --> A run that did not complete is reported as failed.
        when {
            shouldRetrySync(outcome, automatic, runAttemptCount) -> Result.retry()
            outcome == SyncOutcome.COMPLETED -> Result.success()
            else -> Result.failure()
        }
    // KNS <--
    // KUN <--

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_SYNC_PROGRESS,
            notifier.showSyncProgress().build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    companion object {
        // KNS -->
        private val runMutex = Mutex()

        /** One-time automatic work must not replace the periodic schedule. */
        private const val TAG_ONCE = "SyncDataJob:once"
        // KNS <--
        private const val TAG_JOB = "SyncDataJob"
        private const val TAG_AUTO = "$TAG_JOB:auto"
        const val TAG_MANUAL = "$TAG_JOB:manual"
        // KUN -->
        private const val BACKOFF_DELAY_MINUTES = 1L

        /**
         * An automatic run only starts with a connection, so it waits for one instead of being
         * started without and failing at once; its retries then back off exponentially.
         */
        private fun <B : WorkRequest.Builder<B, *>> B.retryWhenConnected(): B =
            setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_DELAY_MINUTES, TimeUnit.MINUTES)

        internal fun oneTimeRequest(
            manual: Boolean,
            forceFull: Boolean = false,
            forcePush: Boolean = false,
        ): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<SyncDataJob>()
                .let { if (manual) it else it.retryWhenConnected() }
                .addTag(TAG_JOB)
                .addTag(if (manual) TAG_MANUAL else TAG_AUTO)
                .setInputData(
                    workDataOf(
                        FORCE_FULL_SYNC_KEY to forceFull,
                        FORCE_PUSH_SYNC_KEY to forcePush,
                    ),
                )
                .build()
        // KUN <--

        suspend fun isRunning(context: Context): Boolean {
            return context.workManager.isRunning(TAG_JOB)
        }

        // SY -->
        suspend fun isRunning(workManager: WorkManager): Boolean {
            return workManager.isRunning(TAG_JOB)
        }
        // SY <--

        fun setupTask(context: Context, prefInterval: Int? = null) {
            val syncPreferences = context.appGraph.syncPreferences
            val interval = prefInterval ?: syncPreferences.syncInterval.get()

            if (interval > 0) {
                val request = PeriodicWorkRequestBuilder<SyncDataJob>(
                    interval.toLong(),
                    TimeUnit.MINUTES,
                    10,
                    TimeUnit.MINUTES,
                )
                    // KUN -->
                    .retryWhenConnected()
                    // KUN <--
                    .addTag(TAG_JOB)
                    .addTag(TAG_AUTO)
                    .build()

                context.workManager.enqueueUniquePeriodicWork(TAG_AUTO, ExistingPeriodicWorkPolicy.UPDATE, request)
            } else {
                context.workManager.cancelUniqueWork(TAG_AUTO)
            }
        }

        suspend fun startNow(
            context: Context,
            manual: Boolean = false,
            // KUN -->
            // One-shot: only affect this run, never persisted in a preference.
            forceFull: Boolean = false,
            forcePush: Boolean = false,
            // KUN <--
        ) {
            // KNS --> Enqueue behind an active run; the mutex prevents simultaneous transfers.
            val tag = if (manual) TAG_MANUAL else TAG_ONCE
            // KNS <--
            // KUN -->
            val request = oneTimeRequest(manual = manual, forceFull = forceFull, forcePush = forcePush)
            // KUN <--
            // KUN -->
            // A force request must not be dropped because a normal manual sync is still queued
            // under the same unique name; KEEP would silently keep the older request.
            // KNS --> Preserve an in-flight run and queue a force request after it.
            val policy = if (forceFull || forcePush) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
            // KNS <--
            context.workManager.enqueueUniqueWork(tag, policy, request)
            // KUN <--
        }

        fun stop(context: Context) {
            // KMK -->
            val syncPreferences = context.appGraph.syncPreferences
            val syncEnabled = syncPreferences.isSyncEnabled()
            // KMK <--
            val wm = context.workManager

            // KMK -->
            // KUN -->
            // Cancelling by tag is non-blocking; the old implementation blocked the calling (main)
            // thread on `getWorkInfos(...).get()`. Both the auto and manual syncs carry TAG_JOB, so
            // this cancels the running sync without waiting on WorkManager's executor.
            wm.cancelAllWorkByTag(TAG_JOB)
            // KUN <--

            val syncStatus: SyncStatus = context.appGraph.syncStatus
            runBlocking { syncStatus.stop() }

            if (syncEnabled) {
                // Re-enqueue the cancelled scheduled work
                setupTask(context)
            }
            // KMK <--
        }
    }
}
