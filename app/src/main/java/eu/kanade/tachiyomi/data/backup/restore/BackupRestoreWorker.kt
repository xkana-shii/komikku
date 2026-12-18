package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.BackupRestoreStatus
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR

class BackupRestoreWorker(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var backupRestorerFactory: BackupRestorer.Factory

    @Inject private lateinit var notifier: BackupNotifier

    // KMK -->
    @Inject private lateinit var backupRestoreStatus: BackupRestoreStatus
    // KMK <--

    override suspend fun doWork(): Result {
        graph.inject(this)

        val uri = inputData.getString(LOCATION_URI_KEY)?.toUri()
        val options = inputData.getBooleanArray(OPTIONS_KEY)?.let { RestoreOptions.fromBooleanArray(it) }

        if (uri == null || options == null) {
            return Result.failure()
        }

        // KMK -->
        backupRestoreStatus.start()
        // KMK <--

        val isSync = inputData.getBoolean(SYNC_KEY, false)
        // KUN -->
        val removeMissingChaptersBefore = inputData.getLong(REMOVE_MISSING_CHAPTERS_BEFORE_KEY, 0L).takeIf { it > 0 }
        // KUN <--

        setForegroundSafely()

        return try {
            withContext(Dispatchers.IO) {
                backupRestorerFactory.create(
                    notifier = notifier,
                    isSync = isSync,
                    // KUN -->
                    removeMissingChaptersBefore = removeMissingChaptersBefore,
                    // KUN <--
                ).restore(
                    uri,
                    options,
                    // KNS -->
                    startedAt = inputData.getLong(STARTED_AT_KEY, 0L).takeIf { it > 0 },
                    // KNS <--
                    // KUN -->
                    replacesMangaCategories = inputData.replacesMangaCategories(),
                    savedSearchOrderComplete = inputData.savedSearchOrderComplete(),
                    // KUN <--
                )
            }
            Result.success()
        } catch (e: Exception) {
            if (e is CancellationException) {
                notifier.showRestoreError(context.stringResource(MR.strings.restoring_backup_canceled))
                // KUN -->
                Result.failure()
                // KUN <--
            } else {
                logcat(LogPriority.ERROR, e)
                notifier.showRestoreError(e.message)
                Result.failure()
            }
        } finally {
            context.cancelNotification(Notifications.ID_RESTORE_PROGRESS)
            // KMK -->
            backupRestoreStatus.stop()
            // KMK <--
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_RESTORE_PROGRESS,
            notifier.showRestoreProgress().build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    companion object {
        suspend fun isRunning(workManager: WorkManager): Boolean {
            return workManager.isRunning(TAG)
        }

        fun start(
            workManager: WorkManager,
            uri: Uri,
            options: RestoreOptions,
            sync: Boolean = false,
            // KUN -->
            removeMissingChaptersBefore: Long? = null,
            replacesMangaCategories: Boolean = false,
            savedSearchOrderComplete: Boolean = true,
            // KUN <--
        ) {
            // SY -->
            // KUN -->
            enqueue(
                workManager,
                uri,
                options,
                sync,
                removeMissingChaptersBefore,
                replacesMangaCategories,
                savedSearchOrderComplete,
            )
            // KUN <--
            // SY <--
        }

        // SY -->

        /**
         * Enqueues a restore and suspends until it finishes, returning whether it
         * succeeded. If another restore is already running (the KEEP policy drops
         * the new request), waits for that one instead — the data can't be applied
         * concurrently either way.
         */
        suspend fun startAndAwaitSuccess(
            context: Context,
            uri: Uri,
            options: RestoreOptions,
            sync: Boolean = false,
            // KUN -->
            removeMissingChaptersBefore: Long? = null,
            replacesMangaCategories: Boolean = false,
            savedSearchOrderComplete: Boolean = true,
            // KUN <--
            // KNS --> when the run began (epoch ms), so a sync's notification times all of it
            startedAt: Long? = null,
            // KNS <--
        ): Boolean {
            // KUN -->
            val request = enqueue(
                context.workManager,
                uri,
                options,
                sync,
                removeMissingChaptersBefore,
                replacesMangaCategories,
                savedSearchOrderComplete,
                // KNS -->
                startedAt,
                // KNS <--
            )
            // KUN <--
            val own = context.workManager.getWorkInfoByIdFlow(request.id)
                .first { it == null || it.state.isFinished }
            if (own != null) {
                return own.state == WorkInfo.State.SUCCEEDED
            }
            val chain = context.workManager.getWorkInfosForUniqueWorkFlow(TAG)
                .first { infos -> infos.all { it.state.isFinished } }
            return chain.all { it.state == WorkInfo.State.SUCCEEDED }
        }

        private fun enqueue(
            workManager: WorkManager,
            uri: Uri,
            options: RestoreOptions,
            sync: Boolean,
            // KUN -->
            removeMissingChaptersBefore: Long?,
            replacesMangaCategories: Boolean,
            savedSearchOrderComplete: Boolean,
            // KUN <--
            // KNS -->
            startedAt: Long? = null,
            // KNS <--
        ): OneTimeWorkRequest {
            // KUN -->
            val inputData = restoreInputData(
                uri = uri.toString(),
                options = options,
                sync = sync,
                replacesMangaCategories = replacesMangaCategories,
                removeMissingChaptersBefore = removeMissingChaptersBefore,
                savedSearchOrderComplete = savedSearchOrderComplete,
                // KNS -->
                startedAt = startedAt,
                // KNS <--
            )
            // KUN <--
            val request = OneTimeWorkRequestBuilder<BackupRestoreWorker>()
                .addTag(TAG)
                .setInputData(inputData)
                .build()
            workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.KEEP, request)
            return request
        }
        // SY <--

        fun stop(context: Context) {
            context.workManager.cancelUniqueWork(TAG)
            // KMK -->
            val backupRestoreStatus: BackupRestoreStatus = context.metroGraph<AppGraph>().backupRestoreStatus
            runBlocking { backupRestoreStatus.stop() }
            // KMK <--
        }
    }
}

private const val TAG = "BackupRestore"

private const val LOCATION_URI_KEY = "location_uri" // String
private const val SYNC_KEY = "sync" // Boolean
private const val OPTIONS_KEY = "options" // BooleanArray

// KNS -->
private const val STARTED_AT_KEY = "started_at" // Long (epoch ms, 0 = when the restore starts)
// KNS <--
// KUN -->
private const val REPLACES_MANGA_CATEGORIES_KEY = "replaces_manga_categories" // Boolean
private const val REMOVE_MISSING_CHAPTERS_BEFORE_KEY = "remove_missing_chapters_before" // Long (epoch seconds, 0 = disabled)
private const val SAVED_SEARCH_ORDER_COMPLETE_KEY = "saved_search_order_complete" // Boolean

internal fun restoreInputData(
    uri: String,
    options: RestoreOptions,
    sync: Boolean,
    replacesMangaCategories: Boolean,
    removeMissingChaptersBefore: Long? = null,
    savedSearchOrderComplete: Boolean = true,
    // KNS -->
    startedAt: Long? = null,
    // KNS <--
): Data = workDataOf(
    LOCATION_URI_KEY to uri,
    SYNC_KEY to sync,
    REPLACES_MANGA_CATEGORIES_KEY to replacesMangaCategories,
    OPTIONS_KEY to options.asBooleanArray(),
    REMOVE_MISSING_CHAPTERS_BEFORE_KEY to (removeMissingChaptersBefore ?: 0L),
    SAVED_SEARCH_ORDER_COMPLETE_KEY to savedSearchOrderComplete,
    // KNS -->
    STARTED_AT_KEY to (startedAt ?: 0L),
    // KNS <--
)

internal fun Data.replacesMangaCategories(): Boolean = getBoolean(REPLACES_MANGA_CATEGORIES_KEY, false)
internal fun Data.savedSearchOrderComplete(): Boolean = getBoolean(SAVED_SEARCH_ORDER_COMPLETE_KEY, true)
// KUN <--
